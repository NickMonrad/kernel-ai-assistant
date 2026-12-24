#include <string>
#include <jni.h>
#include <android/log.h>
#include "sqlite3.h"
#include "sqlite-vec.h"
#include <cstring>
#include <cstdlib>
#include <vector>

#define LOG_TAG "KernelVec"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static bool initialized = false;

static void ensure_vec_registered() {
    if (!initialized) {
        int rc = sqlite3_auto_extension((void(*)(void)) sqlite3_vec_init);
        if (rc == SQLITE_OK) {
            LOGI("sqlite-vec %s registered", SQLITE_VEC_VERSION);
        } else {
            LOGE("sqlite3_auto_extension failed: %d", rc);
        }
        initialized = true;
    }
}

// ── getVersion ──────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jstring JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_getVersion(JNIEnv* env, jobject) {
    ensure_vec_registered();
    return env->NewStringUTF(SQLITE_VEC_VERSION);
}

// ── openDatabase ─────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jlong JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_openDatabase(
        JNIEnv* env, jobject, jstring jpath) {
    ensure_vec_registered();
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    sqlite3* db = nullptr;
    int rc = sqlite3_open(path, &db);
    env->ReleaseStringUTFChars(jpath, path);
    if (rc != SQLITE_OK) {
        LOGE("sqlite3_open failed: %s", sqlite3_errmsg(db));
        sqlite3_close(db);
        return 0L;
    }
    sqlite3_exec(db, "PRAGMA journal_mode=WAL", nullptr, nullptr, nullptr);
    return reinterpret_cast<jlong>(db);
}

// ── closeDatabase ────────────────────────────────────────────────────────────
extern "C" JNIEXPORT void JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_closeDatabase(
        JNIEnv*, jobject, jlong handle) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    if (db) sqlite3_close(db);
}

// ── exec ─────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jstring JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_exec(
        JNIEnv* env, jobject, jlong handle, jstring jsql) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    const char* sql = env->GetStringUTFChars(jsql, nullptr);
    char* errmsg = nullptr;
    int rc = sqlite3_exec(db, sql, nullptr, nullptr, &errmsg);
    env->ReleaseStringUTFChars(jsql, sql);
    if (rc != SQLITE_OK) {
        jstring jerr = env->NewStringUTF(errmsg ? errmsg : "unknown error");
        sqlite3_free(errmsg);
        return jerr;
    }
    return nullptr; // null == success
}

// ── upsert ───────────────────────────────────────────────────────────────────
// sqlite-vec vec0 virtual tables do not support conflict-resolution clauses
// (INSERT OR REPLACE), so we use DELETE + INSERT inside a savepoint instead.
// Every path ends with the savepoint released: a failed write is rolled back to it and then released, so the outer
// transaction is never left open (#2963). The error text is copied before any rollback, because the rollback changes
// what sqlite3_errmsg reports. The connection is shared across threads only under the Kotlin lock (#2963).
extern "C" JNIEXPORT jstring JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_upsert(
        JNIEnv* env, jobject, jlong handle, jstring jtable, jlong rowId, jfloatArray jembedding) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    const char* table = env->GetStringUTFChars(jtable, nullptr);

    jsize dims = env->GetArrayLength(jembedding);
    jfloat* floats = env->GetFloatArrayElements(jembedding, nullptr);

    // Every failure is recorded as text copied straight after the failing call, before any rollback can change it (#2963).
    std::string error;
    int sp_rc = sqlite3_exec(db, "SAVEPOINT vec_upsert", nullptr, nullptr, nullptr);
    if (sp_rc != SQLITE_OK) {
        error = sqlite3_errmsg(db);
    } else {
        // Delete any existing row first (no-op if absent). A failure here is reported as the delete's own error.
        bool delete_ok = true;
        char del_sql[256];
        snprintf(del_sql, sizeof(del_sql), "DELETE FROM %s WHERE rowid = ?", table);
        sqlite3_stmt* del_stmt = nullptr;
        int drc = sqlite3_prepare_v2(db, del_sql, -1, &del_stmt, nullptr);
        if (drc == SQLITE_OK) {
            sqlite3_bind_int64(del_stmt, 1, rowId);
            drc = sqlite3_step(del_stmt);
            if (drc != SQLITE_DONE) error = sqlite3_errmsg(db);
            sqlite3_finalize(del_stmt);
        } else {
            error = sqlite3_errmsg(db);
        }
        if (drc != SQLITE_DONE) delete_ok = false;

        if (delete_ok) {
            // Insert the new vector
            char ins_sql[256];
            snprintf(ins_sql, sizeof(ins_sql),
                     "INSERT INTO %s(rowid, embedding) VALUES (?, ?)", table);
            sqlite3_stmt* stmt = nullptr;
            int rc = sqlite3_prepare_v2(db, ins_sql, -1, &stmt, nullptr);
            if (rc == SQLITE_OK) {
                sqlite3_bind_int64(stmt, 1, rowId);
                sqlite3_bind_blob(stmt, 2, floats, dims * sizeof(float), SQLITE_STATIC);
                rc = sqlite3_step(stmt);
                if (rc != SQLITE_DONE) error = sqlite3_errmsg(db);
                sqlite3_finalize(stmt);
            } else {
                error = sqlite3_errmsg(db);
            }

            if (rc == SQLITE_DONE) {
                if (sqlite3_exec(db, "RELEASE vec_upsert", nullptr, nullptr, nullptr) == SQLITE_OK) {
                    error.clear();
                } else {
                    error = sqlite3_errmsg(db);
                    sqlite3_exec(db, "ROLLBACK TO vec_upsert", nullptr, nullptr, nullptr);
                    sqlite3_exec(db, "RELEASE vec_upsert", nullptr, nullptr, nullptr);
                }
            } else {
                sqlite3_exec(db, "ROLLBACK TO vec_upsert", nullptr, nullptr, nullptr);
                sqlite3_exec(db, "RELEASE vec_upsert", nullptr, nullptr, nullptr);
            }
        } else {
            sqlite3_exec(db, "ROLLBACK TO vec_upsert", nullptr, nullptr, nullptr);
            sqlite3_exec(db, "RELEASE vec_upsert", nullptr, nullptr, nullptr);
        }

        // Nothing may stay open after an upsert: a plain ROLLBACK if a transaction is still active (#2963).
        if (!sqlite3_get_autocommit(db)) {
            if (sqlite3_exec(db, "ROLLBACK", nullptr, nullptr, nullptr) != SQLITE_OK && error.empty()) {
                error = sqlite3_errmsg(db);
            }
        }
    }

    env->ReleaseFloatArrayElements(jembedding, floats, JNI_ABORT);
    env->ReleaseStringUTFChars(jtable, table);

    if (!error.empty()) {
        return env->NewStringUTF(error.c_str());
    }
    return nullptr;
}

// ── delete ───────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jstring JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_deleteRow(
        JNIEnv* env, jobject, jlong handle, jstring jtable, jlong rowId) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    const char* table = env->GetStringUTFChars(jtable, nullptr);

    char sql[256];
    snprintf(sql, sizeof(sql), "DELETE FROM %s WHERE rowid = ?", table);

    sqlite3_stmt* stmt = nullptr;
    int rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr);
    if (rc == SQLITE_OK) {
        sqlite3_bind_int64(stmt, 1, rowId);
        rc = sqlite3_step(stmt);
        sqlite3_finalize(stmt);
    }
    env->ReleaseStringUTFChars(jtable, table);

    if (rc != SQLITE_DONE) {
        return env->NewStringUTF(sqlite3_errmsg(db));
    }
    return nullptr;
}

// ── search ───────────────────────────────────────────────────────────────────
// Returns a flat double[] of [rowId0, dist0, rowId1, dist1, ...] pairs.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_search(
        JNIEnv* env, jobject, jlong handle, jstring jtable, jfloatArray jquery, jint requestedK) {
    // Clamped: the result buffer is sized from k, and no caller asks for more than a few dozen (#2940).
    const jint k = requestedK > 4096 ? 4096 : requestedK;
    auto* db = reinterpret_cast<sqlite3*>(handle);
    const char* table = env->GetStringUTFChars(jtable, nullptr);

    jsize dims = env->GetArrayLength(jquery);
    jfloat* queryFloats = env->GetFloatArrayElements(jquery, nullptr);

    char sql[256];
    snprintf(sql, sizeof(sql),
             "SELECT rowid, distance FROM %s WHERE embedding MATCH ? AND k = ?", table);

    sqlite3_stmt* stmt = nullptr;
    jdoubleArray result = env->NewDoubleArray(0);

    int rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr);
    if (rc != SQLITE_OK) {
        LOGE("search prepare failed for '%s': %s", table, sqlite3_errmsg(db));
    } else {
        sqlite3_bind_blob(stmt, 1, queryFloats, dims * sizeof(float), SQLITE_STATIC);
        sqlite3_bind_int(stmt, 2, k);

        // Sized from k: a fixed buffer overflowed for k above 100 (#2940).
        std::vector<double> rows(static_cast<size_t>(k > 0 ? k : 0) * 2);
        int count = 0;
        while (sqlite3_step(stmt) == SQLITE_ROW && count < k) {
            rows[count * 2]     = static_cast<double>(sqlite3_column_int64(stmt, 0));
            rows[count * 2 + 1] = sqlite3_column_double(stmt, 1);
            count++;
        }
        sqlite3_finalize(stmt);

        result = env->NewDoubleArray(count * 2);
        if (count > 0) {
            env->SetDoubleArrayRegion(result, 0, count * 2, rows.data());
        }
    }

    env->ReleaseFloatArrayElements(jquery, queryFloats, JNI_ABORT);
    env->ReleaseStringUTFChars(jtable, table);
    return result;
}

// ── filtered search (#2875) ──────────────────────────────────────────────────
// KNN over only the rows in [jrowIds]. vec0 applies `rowid IN (...)` inside its scan, before the top-k is kept, so the
// result does not depend on how many other rows the table holds. The ids are bound as parameters (the caller keeps the
// count under SQLITE_MAX_VARIABLE_NUMBER). Returns a flat double[] of [rowId0, dist0, ...], at most k pairs.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_searchInRowIds(
        JNIEnv* env, jobject, jlong handle, jstring jtable, jfloatArray jquery, jint k, jlongArray jrowIds) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    jdoubleArray empty = env->NewDoubleArray(0);
    jsize nIds = env->GetArrayLength(jrowIds);
    if (nIds == 0 || k <= 0) {
        return empty;
    }
    const char* table = env->GetStringUTFChars(jtable, nullptr);
    jsize dims = env->GetArrayLength(jquery);
    jfloat* queryFloats = env->GetFloatArrayElements(jquery, nullptr);
    jlong* ids = env->GetLongArrayElements(jrowIds, nullptr);

    // SQLite rewrites `rowid IN (?)` with one item into `rowid = ?`, which vec0 ignores in a KNN plan: it searches every
    // chat and the filter is applied afterwards. So a single candidate is bound twice and the list keeps its IN form (#2875).
    // The extra bind has the same value.
    const jsize nBound = nIds < 2 ? 2 : nIds;
    std::string sql = std::string("SELECT rowid, distance FROM ") + table
        + " WHERE embedding MATCH ? AND k = ? AND rowid IN (?";
    for (jsize i = 1; i < nBound; i++) {
        sql += ",?";
    }
    sql += ")";

    jdoubleArray result = empty;
    sqlite3_stmt* stmt = nullptr;
    int rc = sqlite3_prepare_v2(db, sql.c_str(), -1, &stmt, nullptr);
    if (rc != SQLITE_OK) {
        LOGE("filtered search prepare failed for '%s': %s", table, sqlite3_errmsg(db));
    } else {
        sqlite3_bind_blob(stmt, 1, queryFloats, dims * sizeof(float), SQLITE_STATIC);
        sqlite3_bind_int(stmt, 2, k);
        for (jsize i = 0; i < nBound; i++) {
            sqlite3_bind_int64(stmt, 3 + i, static_cast<sqlite3_int64>(ids[i < nIds ? i : 0]));
        }
        std::vector<double> rows;
        int stepRc = SQLITE_DONE;
        while ((stepRc = sqlite3_step(stmt)) == SQLITE_ROW && static_cast<int>(rows.size() / 2) < k) {
            rows.push_back(static_cast<double>(sqlite3_column_int64(stmt, 0)));
            rows.push_back(sqlite3_column_double(stmt, 1));
        }
        if (stepRc != SQLITE_ROW && stepRc != SQLITE_DONE) {
            LOGE("filtered search step failed for '%s': rc=%d %s", table, stepRc, sqlite3_errmsg(db));
        }
        sqlite3_finalize(stmt);

        result = env->NewDoubleArray(static_cast<jsize>(rows.size()));
        if (!rows.empty()) {
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(rows.size()), rows.data());
        }
    }

    env->ReleaseLongArrayElements(jrowIds, ids, JNI_ABORT);
    env->ReleaseFloatArrayElements(jquery, queryFloats, JNI_ABORT);
    env->ReleaseStringUTFChars(jtable, table);
    return result;
}

// ── table exists ─────────────────────────────────────────────────────────────
// 1 when the table is in the database, 0 when it is not, -1 when SQLite cannot answer (#2940).
extern "C" JNIEXPORT jint JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_tableExists(
        JNIEnv* env, jobject, jlong handle, jstring jtable) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    if (!db) return -1;
    const char* table = env->GetStringUTFChars(jtable, nullptr);

    int result = -1;
    sqlite3_stmt* stmt = nullptr;
    if (sqlite3_prepare_v2(db, "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", -1, &stmt, nullptr) == SQLITE_OK) {
        sqlite3_bind_text(stmt, 1, table, -1, SQLITE_TRANSIENT);
        int rc = sqlite3_step(stmt);
        if (rc == SQLITE_ROW) result = 1;
        else if (rc == SQLITE_DONE) result = 0;
        sqlite3_finalize(stmt);
    }
    env->ReleaseStringUTFChars(jtable, table);
    return result;
}

// ── rowids ───────────────────────────────────────────────────────────────────
// Every rowid in a vec table, from a full scan (#2940 integrity check). Null when SQLite cannot read the table.
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_kernel_ai_core_memory_vector_VectorStoreJni_rowIds(
        JNIEnv* env, jobject, jlong handle, jstring jtable) {
    auto* db = reinterpret_cast<sqlite3*>(handle);
    if (!db) return nullptr;
    const char* table = env->GetStringUTFChars(jtable, nullptr);

    char sql[256];
    snprintf(sql, sizeof(sql), "SELECT rowid FROM %s", table);
    env->ReleaseStringUTFChars(jtable, table);

    sqlite3_stmt* stmt = nullptr;
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK) {
        return nullptr;
    }
    std::vector<jlong> ids;
    int rc;
    while ((rc = sqlite3_step(stmt)) == SQLITE_ROW) {
        ids.push_back(static_cast<jlong>(sqlite3_column_int64(stmt, 0)));
    }
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE) return nullptr;

    jlongArray result = env->NewLongArray(static_cast<jsize>(ids.size()));
    if (!ids.empty()) {
        env->SetLongArrayRegion(result, 0, static_cast<jsize>(ids.size()), ids.data());
    }
    return result;
}
