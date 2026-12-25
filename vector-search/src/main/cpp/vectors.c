// Keeps vectors in a SQLite database and finds the nearest ones with sqlite-vec.
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "sqlite-vec.h"
#include "sqlite3.h"

#define NATIVE(type, name) JNIEXPORT type JNICALL Java_com_localmind_vectors_NativeVectors_##name

static void fail(JNIEnv * env, sqlite3 * db) {
    if ((*env)->ExceptionCheck(env)) return;
    (*env)->ThrowNew(env, (*env)->FindClass(env, "com/localmind/vectors/VectorException"), db ? sqlite3_errmsg(db) : "The index could not be opened");
}

static int run(sqlite3 * db, const char * sql) { return sqlite3_exec(db, sql, NULL, NULL, NULL) == SQLITE_OK; }

NATIVE(jlong, open)(JNIEnv * env, jobject self, jstring path, jint size) {
    const char * name = (*env)->GetStringUTFChars(env, path, NULL);
    if (!name) return 0;
    sqlite3 * db = NULL;
    const int opened = sqlite3_open_v2(name, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, NULL);
    (*env)->ReleaseStringUTFChars(env, path, name);
    char * tables = sqlite3_mprintf(
        "PRAGMA journal_mode = WAL; PRAGMA synchronous = NORMAL; PRAGMA secure_delete = ON;"
        "CREATE TABLE IF NOT EXISTS pieces(id INTEGER PRIMARY KEY, kind INTEGER NOT NULL, source INTEGER NOT NULL, piece INTEGER NOT NULL, length INTEGER NOT NULL);"
        "CREATE INDEX IF NOT EXISTS pieces_source ON pieces(kind, source);"
        "CREATE VIRTUAL TABLE IF NOT EXISTS vectors USING vec0(embedding int8[%d] distance_metric=cosine);", size);
    const int ready = opened == SQLITE_OK && tables && sqlite3_vec_init(db, NULL, NULL) == SQLITE_OK && run(db, tables);
    sqlite3_free(tables);
    if (ready) return (jlong) (intptr_t) db;
    fail(env, db);
    sqlite3_close(db);
    return 0;
}

NATIVE(void, close)(JNIEnv * env, jobject self, jlong handle) { sqlite3_close((sqlite3 *) (intptr_t) handle); }

// Deletes what there is of a source, and adds its new vectors, which stand one behind the other.
NATIVE(void, replace)(JNIEnv * env, jobject self, jlong handle, jint kind, jlong source, jint length, jbyteArray vectors, jint size) {
    sqlite3 * db = (sqlite3 *) (intptr_t) handle;
    const int count = vectors ? (*env)->GetArrayLength(env, vectors) / size : 0;
    jbyte * bytes = count ? (*env)->GetByteArrayElements(env, vectors, NULL) : NULL;
    if (count && !bytes) return;
    sqlite3_stmt * statement = NULL;
    int ok = run(db, "BEGIN");
    const char * deletions[] = {
        "DELETE FROM vectors WHERE rowid IN (SELECT id FROM pieces WHERE kind = ? AND source = ?)", "DELETE FROM pieces WHERE kind = ? AND source = ?",
    };
    for (int i = 0; ok && i < 2; i++) {
        ok = sqlite3_prepare_v2(db, deletions[i], -1, &statement, NULL) == SQLITE_OK;
        if (ok) {
            sqlite3_bind_int(statement, 1, kind);
            sqlite3_bind_int64(statement, 2, source);
            ok = sqlite3_step(statement) == SQLITE_DONE;
        }
        sqlite3_finalize(statement);
    }
    for (int i = 0; ok && i < count; i++) {
        ok = sqlite3_prepare_v2(db, "INSERT INTO pieces(kind, source, piece, length) VALUES(?, ?, ?, ?)", -1, &statement, NULL) == SQLITE_OK;
        if (ok) {
            sqlite3_bind_int(statement, 1, kind);
            sqlite3_bind_int64(statement, 2, source);
            sqlite3_bind_int(statement, 3, i);
            sqlite3_bind_int(statement, 4, length);
            ok = sqlite3_step(statement) == SQLITE_DONE;
        }
        sqlite3_finalize(statement);
        ok = ok && sqlite3_prepare_v2(db, "INSERT INTO vectors(rowid, embedding) VALUES(last_insert_rowid(), vec_int8(?))", -1, &statement, NULL) == SQLITE_OK;
        if (ok) {
            sqlite3_bind_blob(statement, 1, bytes + (size_t) i * size, size, SQLITE_STATIC);
            ok = sqlite3_step(statement) == SQLITE_DONE;
            sqlite3_finalize(statement);
        }
    }
    if (ok) ok = run(db, "COMMIT");
    if (!ok) {
        fail(env, db);
        run(db, "ROLLBACK");
    }
    if (bytes) (*env)->ReleaseByteArrayElements(env, vectors, bytes, JNI_ABORT);
}

typedef struct { jlong * items; jsize count, room; } numbers;

static int add(numbers * list, jlong value) {
    if (list->count == list->room) {
        const jsize room = list->room ? list->room * 2 : 256;
        jlong * items = realloc(list->items, room * sizeof(jlong));
        if (!items) return 0;
        list->items = items;
        list->room = room;
    }
    list->items[list->count++] = value;
    return 1;
}

static jlongArray finish(JNIEnv * env, sqlite3 * db, sqlite3_stmt * statement, numbers * list, int result) {
    jlongArray array = NULL;
    if (result == SQLITE_DONE) {
        array = (*env)->NewLongArray(env, list->count);
        if (array) (*env)->SetLongArrayRegion(env, array, 0, list->count, list->items);
    } else {
        fail(env, db);
    }
    sqlite3_finalize(statement);
    free(list->items);
    return array;
}

// Kind, source and length of everything there is.
NATIVE(jlongArray, sources)(JNIEnv * env, jobject self, jlong handle) {
    sqlite3 * db = (sqlite3 *) (intptr_t) handle;
    sqlite3_stmt * statement = NULL;
    numbers list = {0};
    int result = sqlite3_prepare_v2(db, "SELECT kind, source, length FROM pieces WHERE piece = 0", -1, &statement, NULL);
    if (result == SQLITE_OK) {
        while ((result = sqlite3_step(statement)) == SQLITE_ROW) {
            for (int i = 0; i < 3; i++) if (!add(&list, sqlite3_column_int64(statement, i))) result = SQLITE_NOMEM;
            if (result == SQLITE_NOMEM) break;
        }
    }
    return finish(env, db, statement, &list, result);
}

// Kind, source, piece and similarity in millionths, the nearest first.
NATIVE(jlongArray, nearest)(JNIEnv * env, jobject self, jlong handle, jbyteArray vector, jint count) {
    sqlite3 * db = (sqlite3 *) (intptr_t) handle;
    sqlite3_stmt * statement = NULL;
    numbers list = {0};
    const jsize size = (*env)->GetArrayLength(env, vector);
    jbyte * bytes = (*env)->GetByteArrayElements(env, vector, NULL);
    if (!bytes) return NULL;
    int result = sqlite3_prepare_v2(db,
        "SELECT p.kind, p.source, p.piece, v.distance FROM vectors v JOIN pieces p ON p.id = v.rowid WHERE v.embedding MATCH vec_int8(?) AND k = ? ORDER BY v.distance",
        -1, &statement, NULL);
    if (result == SQLITE_OK) {
        sqlite3_bind_blob(statement, 1, bytes, size, SQLITE_STATIC);
        sqlite3_bind_int(statement, 2, count);
        while ((result = sqlite3_step(statement)) == SQLITE_ROW) {
            const jlong similarity = (jlong) ((1.0 - sqlite3_column_double(statement, 3)) * 1e6);
            if (!add(&list, sqlite3_column_int64(statement, 0)) || !add(&list, sqlite3_column_int64(statement, 1)) ||
                !add(&list, sqlite3_column_int64(statement, 2)) || !add(&list, similarity)) {
                result = SQLITE_NOMEM;
                break;
            }
        }
    }
    jlongArray array = finish(env, db, statement, &list, result);
    (*env)->ReleaseByteArrayElements(env, vector, bytes, JNI_ABORT);
    return array;
}
