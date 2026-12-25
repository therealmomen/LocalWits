// Stands between LiteRT-LM and the OpenCL driver of the phone, under the name of the driver. The work of the model gets a low priority
// and is handed over in short pieces, so that the screen of the phone does not have to wait for it. LiteRT-LM 0.21.0 can do a part of
// this itself, but offers no way to switch it on.
//
// Why pieces: a processor for graphics finishes a job before it begins one of higher priority, and some models have jobs of 240 ms.
// Why not a clFinish after each piece: the processor would do nothing for milliseconds each time. Events tell what
// each piece has cost, and small jobs share a batch.

#include <dlfcn.h>
#include <time.h>
#include <unistd.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>

#include "functions.h"

#define EXPORT extern "C" __attribute__((visibility("default")))

using Handle = void *;

namespace {
constexpr uint64_t kProperties = 0x1093;   // CL_QUEUE_PROPERTIES
constexpr uint64_t kOutOfOrder = 1 << 0;   // CL_QUEUE_OUT_OF_ORDER_EXEC_MODE_ENABLE
constexpr uint64_t kProfiling = 1 << 1;    // CL_QUEUE_PROFILING_ENABLE
constexpr uint64_t kPriority = 0x1096;     // CL_QUEUE_PRIORITY_KHR
constexpr uint64_t kLow = 1 << 2;          // CL_QUEUE_PRIORITY_LOW_KHR
constexpr uint32_t kExtensions = 0x1030;   // CL_DEVICE_EXTENSIONS
constexpr uint32_t kStatus = 0x11D3;       // CL_EVENT_COMMAND_EXECUTION_STATUS
constexpr uint32_t kStarted = 0x1282;      // CL_PROFILING_COMMAND_START
constexpr uint32_t kEnded = 0x1283;        // CL_PROFILING_COMMAND_END
constexpr int32_t kInvalidOperation = -59; // CL_INVALID_OPERATION
constexpr const char *kWhole = "share_whole"; // the name of an empty kernel, in programs that must not be split

enum Mode { OFF = 0, LOW = 1, SLICES = 2 };

// Light work are the many small jobs of writing. The screen gets in between them, so several batches of it may wait at the driver.
// Heavy work leaves no such gaps, mostly while reading. While something can move on the screen, only one short batch of it may be there,
// so that the processor has a moment for others after each. Otherwise it is treated like light work, which is faster. Whether something
// can move is what the app says: the times of the driver show no difference between a still screen and a moving one.
enum Knob { LIGHT_WORK, LIGHT_DEPTH, HEAVY_WORK, HEAVY_DEPTH, PIECE, HEAVY_FROM, PROBE_FROM, POLL, FREE_PIECE, MOST_PIECES, KNOBS };
std::atomic<int> knobs[KNOBS] = {6000, 2, 3000, 0, 1500, 700, 2048, 40, 8000, 40}; // times in microseconds

std::atomic<int> mode{OFF};
std::atomic<int> queues{0}, lowQueues{0}, lastError{0}, known{-1}, sources{0}, binaries{0}, wholePrograms{0}, remembered{0};
std::atomic<long> kernels{0}, pieces{0}, batchCount{0}, waited{0}, probes{0}, learning{0};
std::atomic<long> jobs[8], jobsUs[8];
std::atomic<int> longest{0};
std::atomic<long> carefulBatches{0};

Handle (*createQueue)(Handle, Handle, uint64_t, int32_t *);
Handle (*createQueueWith)(Handle, Handle, const uint64_t *, int32_t *);
Handle (*programFromSource)(Handle, uint32_t, const char **, const size_t *, int32_t *);
Handle (*programFromBinary)(Handle, uint32_t, const Handle *, const size_t *, const unsigned char **, int32_t *, int32_t *);
Handle (*createKernel)(Handle, const char *, int32_t *);
int32_t (*releaseKernel)(Handle);
int32_t (*enqueueKernel)(Handle, Handle, uint32_t, const size_t *, const size_t *, const size_t *, uint32_t, const Handle *, Handle *);
void *(*extension)(const char *);
void *(*extensionFor)(Handle, const char *);
int32_t (*finish)(Handle);
int32_t (*flush)(Handle);
int32_t (*waitFor)(uint32_t, const Handle *);
int32_t (*releaseEvent)(Handle);
int32_t (*eventInfo)(Handle, uint32_t, size_t, void *, size_t *);
int32_t (*profilingInfo)(Handle, uint32_t, size_t, void *, size_t *);
int32_t (*deviceInfo)(Handle, uint32_t, size_t, void *, size_t *);

int32_t missing() { return kInvalidOperation; }
void *missingPointer() { return nullptr; }

int64_t nowUs() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000000LL + t.tv_nsec / 1000;
}

bool knowsPriorities(Handle device) {
    if (known < 0) {
        static char text[16384];
        size_t size = 0;
        const bool read = deviceInfo(device, kExtensions, sizeof(text) - 1, text, &size) == 0;
        known = read && strstr(text, "cl_khr_priority_hints") ? 1 : 0;
    }
    return known == 1;
}

// Everything below belongs to this lock.
std::mutex sharing;

// Queues that work in order and measure. Only their work can be split.
Handle ready[16];
int readyCount = 0;

bool isReady(Handle queue) {
    for (int i = 0; i < readyCount; i++) if (ready[i] == queue) return true;
    return false;
}

/** A queue like the one that was asked for, but with a low priority where there is such a thing, and one that can measure. */
Handle sharedQueue(Handle context, Handle device, const uint64_t *properties) {
    if (mode == OFF || !createQueueWith) return nullptr;
    uint64_t all[32];
    int count = 0;
    uint64_t flags = 0;
    for (; properties && properties[count]; count += 2) {
        if (count > 24) return nullptr;
        if (properties[count] == kProperties) flags = properties[count + 1];
    }
    count = 0;
    for (int i = 0; properties && properties[i]; i += 2) {
        if (properties[i] == kProperties || properties[i] == kPriority) continue;
        all[count++] = properties[i];
        all[count++] = properties[i + 1];
    }
    const bool low = knowsPriorities(device);
    const bool measures = mode == SLICES && !(flags & kOutOfOrder);
    if (!low && !measures) return nullptr;
    all[count++] = kProperties;
    all[count++] = measures ? flags | kProfiling : flags;
    if (low) {
        all[count++] = kPriority;
        all[count++] = kLow;
    }
    all[count] = 0;
    int32_t error = 0;
    Handle queue = createQueueWith(context, device, all, &error);
    if (!queue) {
        lastError = error;
        return nullptr;
    }
    if (low) lowQueues++;
    std::lock_guard<std::mutex> lock(sharing);
    if (measures && !isReady(queue) && readyCount < 16) ready[readyCount++] = queue;
    return queue;
}

// The kernels of a model are made in the same order each time, so their number tells what they are, also after a restart.
struct Known { uint32_t number; bool whole; };
std::unordered_map<Handle, Known> numbers;
uint32_t nextNumber = 0;

// What one run of a kernel of this size costs, and how often that was measured.
struct Cost { uint64_t key; int32_t us; int32_t seen; };
constexpr int kCosts = 16384;
Cost costs[kCosts];

Cost *costAt(uint64_t key) {
    for (int i = 0; i < 32; i++) {
        Cost &cost = costs[(key + i) % kCosts];
        if (cost.key == key) return &cost;
        if (cost.key == 0) {
            cost = {key, 0, 0};
            return &cost;
        }
    }
    return nullptr;
}

Cost *costOf(uint32_t number, uint32_t dimensions, const size_t *global) {
    uint64_t key = (number + 1) * 0x9E3779B97F4A7C15ULL;
    for (uint32_t i = 0; i < dimensions; i++) key = (key ^ global[i]) * 0x100000001B3ULL;
    key ^= key >> 29;
    return costAt(key ? key : 1);
}

// The work at the driver of which something is to be learned or that ends a batch, oldest first.
struct Running { Handle event; Cost *cost; int share; bool last; bool ends; };
constexpr int kRunning = 1024;
Running running[kRunning];
int runningFrom = 0, runningCount = 0, batches = 0;
int planned = 0, plannedHeavy = 0; // the batch that is being put together

std::atomic<int64_t> carefulUntil{INT64_MAX}; // something may move on the screen until then
bool isCareful() { return nowUs() < carefulUntil; }

void learn(const Running &r) {
    uint64_t from = 0, to = 0;
    if (profilingInfo(r.event, kStarted, sizeof(from), &from, nullptr) == 0 && profilingInfo(r.event, kEnded, sizeof(to), &to, nullptr) == 0 && to > from) {
        const int64_t us = static_cast<int64_t>(to - from) / 1000 + 1;
        const int i = us < 50 ? 0 : us < 200 ? 1 : us < 1000 ? 2 : us < 4000 ? 3 : us < 10000 ? 4 : us < 30000 ? 5 : us < 100000 ? 6 : 7;
        jobs[i]++;
        jobsUs[i] += us;
        if (us > longest) longest = static_cast<int>(us);
        if (r.cost) {
            int64_t whole = us * 1024 / (r.share > 0 ? r.share : 1);
            if (whole > 10000000) whole = 10000000;
            // A piece takes longer than its share, and the work of others can be in it. So it follows what is less quickly, and what is
            // more slowly. Otherwise more pieces would seem to cost more, and lead to even more pieces.
            const int64_t old = r.cost->us;
            r.cost->us = static_cast<int32_t>(old == 0 ? whole : whole < old ? (old + whole) / 2 : old + (whole < 2 * old ? whole - old : old) / 16) + 1;
            if (r.ends) r.cost->seen++;
        }
    }
    releaseEvent(r.event);
}

/** Waits for one event. Being woken by the driver takes long, so with [poll] this looks every so many microseconds itself. */
void waitForOne(Handle event, int poll) {
    if (poll > 0) {
        for (int64_t until = nowUs() + 50000; nowUs() < until;) {
            int32_t status = 1;
            if (eventInfo(event, kStatus, sizeof(status), &status, nullptr) != 0) break;
            if (status <= 0) return;
            usleep(poll);
        }
    }
    waitFor(1, &event);
}

/** Waits until at most [leave] batches are at the driver. */
void waitUntil(int leave, int poll = 0) {
    if (batches <= leave) return;
    const int64_t before = nowUs();
    while (batches > leave) {
        int i = 0;
        while (!running[(runningFrom + i) % kRunning].last) i++;
        waitForOne(running[(runningFrom + i) % kRunning].event, poll); // what is before it is done as well then
        for (; i >= 0; i--) {
            learn(running[runningFrom]);
            runningFrom = (runningFrom + 1) % kRunning;
            runningCount--;
        }
        batches--;
    }
    waited += nowUs() - before;
}

bool plannedCareful() { return plannedHeavy * 2 > planned && isCareful(); }

void closeBatch(Handle queue) {
    const bool careful = plannedCareful();
    planned = plannedHeavy = 0;
    batchCount++;
    if (careful) carefulBatches++;
    flush(queue);
    waitUntil(careful ? knobs[HEAVY_DEPTH] : knobs[LIGHT_DEPTH], careful ? knobs[POLL].load() : 0);
}

int32_t enqueueInPieces(Handle queue, Handle kernel, uint32_t dimensions, const size_t *offset, const size_t *global, const size_t *local, uint32_t waits, const Handle *wait, Handle *event) {
    std::lock_guard<std::mutex> lock(sharing);
    const auto found = numbers.find(kernel);
    if (!isReady(queue) || found == numbers.end()) return enqueueKernel(queue, kernel, dimensions, offset, global, local, waits, wait, event);
    Cost *cost = costOf(found->second.number, dimensions, global);

    // Cut into whole groups, first into rows along the outermost side and then along the longest other one. The outermost side is that of
    // the results: a row needs only its part of the weights, while every piece along the tokens reads all of them again.
    size_t items = 1;
    for (uint32_t i = 0; i < dimensions; i++) items *= global[i];
    int us = cost ? cost->us : 0;
    const bool unknown = us == 0;
    int outer = 0, inner = 0;
    size_t groups[3] = {1, 1, 1};
    if (!found->second.whole && !offset && local && (!unknown || items >= static_cast<size_t>(knobs[PROBE_FROM]))) {
        bool even = true;
        for (uint32_t i = 0; i < dimensions; i++) even = even && local[i] != 0 && global[i] % local[i] == 0;
        if (even) {
            for (uint32_t i = 0; i < dimensions; i++) groups[i] = global[i] / local[i];
            for (uint32_t i = 0; i < dimensions; i++) if (groups[i] > 1) outer = static_cast<int>(i);
            inner = outer == 0 ? 1 : 0;
            for (int i = 0; i < 3; i++) if (i != outer && groups[i] > groups[inner]) inner = i;
        }
    }
    const size_t rows = groups[outer], columns = groups[inner];
    size_t from[3] = {0, 0, 0}, size[3] = {1, 1, 1};
    for (uint32_t i = 0; i < dimensions; i++) size[i] = global[i];
    bool begins = true;
    auto run = [&](size_t row, size_t rowEnd, size_t column, size_t columnEnd, int us) {
        const bool all = row == 0 && column == 0 && rowEnd == rows && columnEnd == columns;
        const bool ends = rowEnd == rows && columnEnd == columns;
        const bool heavy = us >= knobs[HEAVY_FROM];
        planned += us > 0 ? us : 1;
        if (heavy) plannedHeavy += us;
        const bool last = planned >= (plannedCareful() ? knobs[HEAVY_WORK] : knobs[LIGHT_WORK]) || runningCount > kRunning - 8;
        const bool measured = last || !cost || cost->seen < 3 || (cost->seen < 1000000 && kernels % 64 == 0);
        Handle own = nullptr;
        // Work is done in order, so who waits for an event of all of it gets that of the last piece.
        Handle *done = event && ends ? event : measured ? &own : nullptr;
        if (!all) {
            from[outer] = row * local[outer];
            size[outer] = (rowEnd - row) * local[outer];
            if (columns > 1) {
                from[inner] = column * local[inner];
                size[inner] = (columnEnd - column) * local[inner];
            }
        }
        const int32_t result = enqueueKernel(queue, kernel, dimensions, all ? offset : from, all ? global : size, local, begins ? waits : 0, begins ? wait : nullptr, done);
        if (result != 0) return result;
        begins = false;
        pieces++;
        if (own) {
            running[(runningFrom + runningCount) % kRunning] = {own, cost, static_cast<int>((rowEnd - row) * (columnEnd - column) * 1024 / (rows * columns)), last, ends};
            runningCount++;
            if (last) {
                batches++;
                closeBatch(queue);
            }
        }
        return result;
    };

    size_t probed = 0; // columns of the first row
    size_t parts = 1;  // of the rows
    if (unknown) {
        learning++;
        us = 500;
        if (rows * columns >= 4) {
            // A small piece tells what the rest will cost.
            parts = rows < 4 ? rows : 4;
            probed = columns >= 8 ? columns / 8 : 1;
            waitUntil(0, knobs[POLL]);
            const int32_t result = run(0, rows / parts, 0, probed, knobs[LIGHT_WORK]);
            if (result != 0) return result;
            waitUntil(0, knobs[POLL]);
            probes++;
            us = cost && cost->us ? cost->us : knobs[PIECE].load();
        }
    }
    // Every piece has a price of its own, which grows with the weights of the job. So the biggest jobs get bigger pieces.
    const int least = us / knobs[MOST_PIECES], wantedPiece = isCareful() ? knobs[PIECE] : knobs[FREE_PIECE];
    const int piece = least > wantedPiece ? least : wantedPiece;
    const size_t count = static_cast<size_t>(us / piece + 1);
    if (probed == 0) parts = count < rows ? count : rows;
    size_t each = (count + parts - 1) / parts;
    if (each > columns) each = columns;
    const int cell = static_cast<int>(us / (parts * each));
    for (size_t part = 0; part < parts; part++) {
        const size_t begin = part == 0 ? probed : 0, left = columns - begin;
        for (size_t i = 0; i < each && left > 0; i++) {
            const size_t a = begin + left * i / each, b = begin + left * (i + 1) / each;
            if (a == b) continue;
            const int32_t result = run(rows * part / parts, rows * (part + 1) / parts, a, b, cell);
            if (result != 0) return result;
        }
    }
    return 0;
}

constexpr uint32_t kFile = 0x33534F43; // "COS3"
} // namespace

// Where each function goes on to. passed.S jumps there without touching the arguments.
#define SLOT(name, pointer) extern "C" __attribute__((visibility("hidden"))) void *to_##name = nullptr;
PASSED(SLOT)
#undef SLOT

EXPORT Handle clCreateCommandQueue(Handle context, Handle device, uint64_t properties, int32_t *error) {
    queues++;
    const uint64_t list[] = {kProperties, properties, 0};
    if (Handle queue = sharedQueue(context, device, list)) {
        if (error) *error = 0;
        return queue;
    }
    return createQueue(context, device, properties, error);
}

EXPORT Handle clCreateCommandQueueWithProperties(Handle context, Handle device, const uint64_t *properties, int32_t *error) {
    queues++;
    if (Handle queue = sharedQueue(context, device, properties)) {
        if (error) *error = 0;
        return queue;
    }
    if (createQueueWith) return createQueueWith(context, device, properties, error);
    if (error) *error = kInvalidOperation;
    return nullptr;
}

EXPORT Handle clCreateProgramWithSource(Handle context, uint32_t count, const char **texts, const size_t *lengths, int32_t *error) {
    sources++;
    std::string all;
    for (uint32_t i = 0; i < count; i++) all += lengths && lengths[i] ? std::string(texts[i], lengths[i]) : std::string(texts[i]);
    auto uses = [&all](const char *name) { return all.find(name) != std::string::npos; };
    const bool offsets = uses("get_global_offset");
    // A piece begins at an offset, which get_group_id does not contain.
    if (uses("get_group_id")) all.insert(0, "inline size_t share_group_id(uint side) { return get_group_id(side) + get_global_offset(side) / get_local_size(side); }\n#define get_group_id(side) share_group_id(side)\n");
    // A piece cannot know how big all of it is. The mark is also in the compiled program, which LiteRT-LM keeps for the next time.
    if (offsets || uses("get_global_size") || uses("get_num_groups") || uses("get_global_linear_id")) all += std::string("\n__kernel void ") + kWhole + "() {}\n";
    const char *text = all.c_str();
    const size_t length = all.size();
    return programFromSource(context, 1, &text, &length, error);
}

EXPORT Handle clCreateProgramWithBinary(Handle context, uint32_t count, const Handle *devices, const size_t *lengths, const unsigned char **data, int32_t *status, int32_t *error) {
    binaries++;
    return programFromBinary(context, count, devices, lengths, data, status, error);
}

EXPORT Handle clCreateKernel(Handle program, const char *name, int32_t *error) {
    Handle kernel = createKernel(program, name, error);
    if (!kernel) return kernel;
    int32_t ignored = 0;
    Handle mark = createKernel(program, kWhole, &ignored);
    if (mark) {
        releaseKernel(mark);
        wholePrograms++;
    }
    std::lock_guard<std::mutex> lock(sharing);
    numbers[kernel] = {nextNumber++, mark != nullptr};
    return kernel;
}

EXPORT int32_t clEnqueueNDRangeKernel(Handle queue, Handle kernel, uint32_t dimensions, const size_t *offset, const size_t *global, const size_t *local, uint32_t waits, const Handle *wait, Handle *event) {
    kernels++;
    if (mode == SLICES && dimensions <= 3) return enqueueInPieces(queue, kernel, dimensions, offset, global, local, waits, wait, event);
    return enqueueKernel(queue, kernel, dimensions, offset, global, local, waits, wait, event);
}

EXPORT void *clGetExtensionFunctionAddress(const char *name) { return extension ? extension(name) : nullptr; }
EXPORT void *clGetExtensionFunctionAddressForPlatform(Handle platform, const char *name) { return extensionFor ? extensionFor(platform, name) : nullptr; }

/** Has to come before the first other call. False when [driver] is not one that this works with. */
EXPORT bool share_start(void *driver) {
#define TAKE(pointer, name) pointer = reinterpret_cast<decltype(pointer)>(dlsym(driver, name))
    TAKE(createQueue, "clCreateCommandQueue");
    TAKE(createQueueWith, "clCreateCommandQueueWithProperties");
    TAKE(programFromSource, "clCreateProgramWithSource");
    TAKE(programFromBinary, "clCreateProgramWithBinary");
    TAKE(createKernel, "clCreateKernel");
    TAKE(releaseKernel, "clReleaseKernel");
    TAKE(enqueueKernel, "clEnqueueNDRangeKernel");
    TAKE(extension, "clGetExtensionFunctionAddress");
    TAKE(extensionFor, "clGetExtensionFunctionAddressForPlatform");
    TAKE(finish, "clFinish");
    TAKE(flush, "clFlush");
    TAKE(waitFor, "clWaitForEvents");
    TAKE(releaseEvent, "clReleaseEvent");
    TAKE(eventInfo, "clGetEventInfo");
    TAKE(profilingInfo, "clGetEventProfilingInfo");
    TAKE(deviceInfo, "clGetDeviceInfo");
#undef TAKE
#define FIND(name, pointer) \
    to_##name = dlsym(driver, #name); \
    if (!to_##name) to_##name = (pointer) ? reinterpret_cast<void *>(missingPointer) : reinterpret_cast<void *>(missing);
    PASSED(FIND)
#undef FIND
    return createQueue && programFromSource && programFromBinary && createKernel && releaseKernel && enqueueKernel && finish && flush && waitFor && releaseEvent && eventInfo && profilingInfo && deviceInfo;
}

EXPORT void share_mode(int value) { mode = value; }

/** Something may move on the screen for so long from now on; always if [millis] is negative. */
EXPORT void share_careful(int64_t millis) { carefulUntil = millis < 0 ? INT64_MAX : nowUs() + millis * 1000; }

/** Only for measuring. */
EXPORT void share_tune(int what, int value) { if (what >= 0 && what < KNOBS) knobs[what] = value; }

/** Another model is about to be loaded. What its work costs is in the file at [path], if it has run before. */
EXPORT void share_begin(const char *path) {
    std::lock_guard<std::mutex> lock(sharing);
    waitUntil(0);
    for (; runningCount > 0; runningCount--, runningFrom = (runningFrom + 1) % kRunning) releaseEvent(running[runningFrom].event);
    planned = plannedHeavy = 0;
    numbers.clear();
    nextNumber = 0;
    memset(costs, 0, sizeof(costs));
    remembered = 0;
    FILE *file = fopen(path, "rb");
    if (!file) return;
    uint32_t head = 0;
    if (fread(&head, sizeof(head), 1, file) == 1 && head == kFile) {
        Cost read{};
        while (remembered < kCosts / 2 && fread(&read, sizeof(read), 1, file) == 1) {
            if (read.key == 0 || read.us <= 0 || read.us > 10000100) continue;
            // It is measured once more, in case something has changed.
            if (Cost *cost = costAt(read.key)) { cost->us = read.us; cost->seen = 2; remembered++; }
        }
    }
    fclose(file);
}

EXPORT void share_save(const char *path) {
    std::lock_guard<std::mutex> lock(sharing);
    const std::string part = std::string(path) + ".part";
    FILE *file = fopen(part.c_str(), "wb");
    if (!file) return;
    bool written = fwrite(&kFile, sizeof(kFile), 1, file) == 1;
    for (const Cost &cost : costs) if (cost.key && cost.us > 0) written = written && fwrite(&cost, sizeof(cost), 1, file) == 1;
    written = fclose(file) == 0 && written;
    if (!written || rename(part.c_str(), path) != 0) remove(part.c_str());
}

EXPORT void share_report(char *text, size_t size) {
    int used = snprintf(text, size, "mode %d, priorities %d, queues %d (low %d, ready %d, error %d), sources %d, binaries %d, whole %d, kernels %ld, pieces %ld, batches %ld, waited %ld ms, remembered %d, new %ld, probes %ld, longest %d us; jobs<50us,<200,<1ms,<4,<10,<30,<100,more:",
             mode.load(), known.load(), queues.load(), lowQueues.load(), readyCount, lastError.load(), sources.load(), binaries.load(), wholePrograms.load(), kernels.exchange(0), pieces.exchange(0), batchCount.exchange(0), waited.exchange(0) / 1000,
             remembered.load(), learning.exchange(0), probes.exchange(0), longest.exchange(0));
    for (int i = 0; i < 8 && used > 0 && static_cast<size_t>(used) < size; i++) {
        used += snprintf(text + used, size - used, " %ld=%ldms", jobs[i].exchange(0), jobsUs[i].exchange(0) / 1000);
    }
    if (used > 0 && static_cast<size_t>(used) < size) used += snprintf(text + used, size - used, "; careful %ld", carefulBatches.exchange(0));
}
