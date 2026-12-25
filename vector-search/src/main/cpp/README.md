Unchanged sources of others:

- `sqlite3.c`, `sqlite3.h`, `sqlite3ext.h`: SQLite 3.55.0, https://sqlite.org/2026/sqlite-amalgamation-3550000.zip, public domain
- `sqlite-vec.c`, `sqlite-vec.h`: sqlite-vec 0.1.9 by Alex Garcia, https://github.com/asg017/sqlite-vec, MIT or Apache 2.0

Android's own SQLite can load no extensions, so sqlite-vec comes with one of its own. `vectors.c` connects both to Kotlin.
