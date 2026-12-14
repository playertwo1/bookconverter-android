#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <limits.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <errno.h>
#include <android/log.h>

#include <mobi.h>

#define LOG_TAG "NativeMobiBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static int mkdir_p(const char *path) {
    char tmp[1024];
    char *p = NULL;
    size_t len;
    struct stat st;

    if (!path || !*path) return -1;
    int n = snprintf(tmp, sizeof(tmp), "%s", path);
    if (n < 0 || (size_t)n >= sizeof(tmp)) {
        LOGE("Directory path exceeds buffer size");
        return -1;
    }
    len = (size_t)n;
    if (len == 0) return -1;
    while (len > 1 && tmp[len - 1] == '/') {
        tmp[--len] = '\0';
    }

    for (p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, 0755) != 0 && errno != EEXIST) {
                LOGE("Failed to create parent directory: %s (errno: %d)", tmp, errno);
                return -1;
            }
            *p = '/';
        }
    }
    if (mkdir(tmp, 0755) != 0) {
        if (errno != EEXIST || stat(tmp, &st) != 0 || !S_ISDIR(st.st_mode)) {
            LOGE("Failed to create directory: %s (errno: %d)", tmp, errno);
            return -1;
        }
    }
    return 0;
}

static int ensure_dir(const char *path) {
    struct stat st;
    if (!path || !*path) return -1;
    if (stat(path, &st) == 0) {
        if (S_ISDIR(st.st_mode)) return 0;
        return -1;
    }
    return mkdir_p(path);
}

static int write_file_data(const char *path, const unsigned char *data, size_t size) {
    FILE *f = fopen(path, "wb");
    if (!f) {
        LOGE("Failed to open file for writing: %s (errno: %d)", path, errno);
        return -1;
    }
    if (size > 0) {
        if (data == NULL || fwrite(data, 1, size, f) != size) {
            LOGE("Failed to write %zu bytes to %s (errno: %d)", size, path, errno);
            fclose(f);
            return -1;
        }
    }
    if (fclose(f) != 0) {
        LOGE("Failed to close file after writing: %s (errno: %d)", path, errno);
        return -1;
    }
    return 0;
}

/*
 * Decodes a NUL-terminated UTF-8 byte sequence into UTF-16 jchar units and
 * constructs a Java String via NewString (avoiding NewStringUTF's Modified UTF-8
 * requirements that abort ART on 4-byte UTF-8 or malformed bytes).
 * Valid 4-byte sequences become surrogate pairs; overlong encodings, lone
 * surrogates, out-of-range code points, and truncated/invalid byte sequences
 * map to U+FFFD without reading past the NUL terminator.
 */
static jstring utf8_to_jstring(JNIEnv *env, const char *utf8) {
    if (utf8 == NULL) {
        return NULL;
    }
    if (utf8[0] == '\0') {
        jchar empty = 0;
        return (*env)->NewString(env, &empty, 0);
    }

    size_t byte_len = strlen(utf8);
    if (byte_len > (size_t)INT32_MAX || byte_len > SIZE_MAX / sizeof(jchar)) {
        LOGE("UTF-8 metadata string is too large (%zu bytes)", byte_len);
        return NULL;
    }

    /* Every input byte produces at most one UTF-16 code unit (4 bytes -> 2 jchars). */
    jchar *utf16 = (jchar *)malloc(byte_len * sizeof(jchar));
    if (!utf16) {
        LOGE("Failed to allocate UTF-16 buffer for %zu bytes", byte_len);
        return NULL;
    }

    const unsigned char *s = (const unsigned char *)utf8;
    size_t i = 0;
    size_t out = 0;

    while (s[i] != '\0') {
        unsigned char b0 = s[i];
        if (b0 < 0x80) {
            utf16[out++] = (jchar)b0;
            i += 1;
        } else if (b0 >= 0xC2 && b0 <= 0xDF) {
            unsigned char b1 = s[i + 1];
            if ((b1 & 0xC0) == 0x80) {
                uint32_t cp = ((uint32_t)(b0 & 0x1F) << 6) | (uint32_t)(b1 & 0x3F);
                utf16[out++] = (jchar)cp;
                i += 2;
            } else {
                utf16[out++] = 0xFFFD;
                i += 1;
            }
        } else if (b0 >= 0xE0 && b0 <= 0xEF) {
            unsigned char b1 = s[i + 1];
            int b1_valid;
            if (b0 == 0xE0) {
                b1_valid = (b1 >= 0xA0 && b1 <= 0xBF);
            } else if (b0 == 0xED) {
                b1_valid = (b1 >= 0x80 && b1 <= 0x9F);
            } else {
                b1_valid = ((b1 & 0xC0) == 0x80);
            }

            if (b1_valid) {
                unsigned char b2 = s[i + 2];
                if ((b2 & 0xC0) == 0x80) {
                    uint32_t cp = ((uint32_t)(b0 & 0x0F) << 12) |
                                  ((uint32_t)(b1 & 0x3F) << 6) |
                                  (uint32_t)(b2 & 0x3F);
                    utf16[out++] = (jchar)cp;
                    i += 3;
                } else {
                    utf16[out++] = 0xFFFD;
                    i += 2;
                }
            } else {
                utf16[out++] = 0xFFFD;
                i += 1;
            }
        } else if (b0 >= 0xF0 && b0 <= 0xF4) {
            unsigned char b1 = s[i + 1];
            int b1_valid;
            if (b0 == 0xF0) {
                b1_valid = (b1 >= 0x90 && b1 <= 0xBF);
            } else if (b0 == 0xF4) {
                b1_valid = (b1 >= 0x80 && b1 <= 0x8F);
            } else {
                b1_valid = ((b1 & 0xC0) == 0x80);
            }

            if (b1_valid) {
                unsigned char b2 = s[i + 2];
                if ((b2 & 0xC0) == 0x80) {
                    unsigned char b3 = s[i + 3];
                    if ((b3 & 0xC0) == 0x80) {
                        uint32_t cp = ((uint32_t)(b0 & 0x07) << 18) |
                                      ((uint32_t)(b1 & 0x3F) << 12) |
                                      ((uint32_t)(b2 & 0x3F) << 6) |
                                      (uint32_t)(b3 & 0x3F);
                        cp -= 0x10000;
                        utf16[out++] = (jchar)(0xD800 | (cp >> 10));
                        utf16[out++] = (jchar)(0xDC00 | (cp & 0x3FF));
                        i += 4;
                    } else {
                        utf16[out++] = 0xFFFD;
                        i += 3;
                    }
                } else {
                    utf16[out++] = 0xFFFD;
                    i += 2;
                }
            } else {
                utf16[out++] = 0xFFFD;
                i += 1;
            }
        } else {
            utf16[out++] = 0xFFFD;
            i += 1;
        }
    }

    jstring result = (*env)->NewString(env, utf16, (jsize)out);
    free(utf16);
    return result;
}

static jobjectArray make_result(
    JNIEnv *env,
    const char *status,
    const char *format,
    const char *title,
    const char *author,
    const char *language,
    const char *error_msg
) {
    jclass string_cls = (*env)->FindClass(env, "java/lang/String");
    if (!string_cls) {
        return NULL;
    }

    jobjectArray arr = (*env)->NewObjectArray(env, 6, string_cls, NULL);
    (*env)->DeleteLocalRef(env, string_cls);
    if (!arr) {
        return NULL;
    }

    const char *values[6] = {status, format, title, author, language, error_msg};
    for (int i = 0; i < 6; i++) {
        if (values[i] != NULL) {
            jstring s = utf8_to_jstring(env, values[i]);
            if (!s) {
                (*env)->DeleteLocalRef(env, arr);
                return NULL;
            }
            (*env)->SetObjectArrayElement(env, arr, i, s);
            (*env)->DeleteLocalRef(env, s);
        }
    }
    return arr;
}

JNIEXPORT jobjectArray JNICALL
Java_io_github_playertwo1_bookconverter_data_NativeMobiBridge_extractMobiToDir(
    JNIEnv *env,
    jobject thiz,
    jstring inputPath,
    jstring outputDir
) {
    (void)thiz;

    const char *c_input = NULL;
    const char *c_output = NULL;
    MOBIData *m = NULL;
    MOBIRawml *rawml = NULL;
    char *meta_title = NULL;
    char *meta_author = NULL;
    char *meta_language = NULL;
    const char *status = "ERROR";
    const char *fmt = "";
    const char *error_msg = NULL;
    int include_meta = 0;
    jobjectArray res = NULL;

    if (!inputPath || !outputDir) {
        error_msg = "Invalid input/output null argument";
        goto cleanup;
    }

    c_input = (*env)->GetStringUTFChars(env, inputPath, NULL);
    c_output = (*env)->GetStringUTFChars(env, outputDir, NULL);
    if (!c_input || !c_output) {
        error_msg = "Failed to get path UTF strings";
        goto cleanup;
    }

    char markup_dir[1024];
    char resources_dir[1024];
    int markup_len = snprintf(markup_dir, sizeof(markup_dir), "%s/markup", c_output);
    int resources_len = snprintf(resources_dir, sizeof(resources_dir), "%s/resources", c_output);
    if (markup_len < 0 || (size_t)markup_len >= sizeof(markup_dir) ||
        resources_len < 0 || (size_t)resources_len >= sizeof(resources_dir)) {
        LOGE("Output directory path exceeds buffer size");
        error_msg = "Output directory path is too long";
        goto cleanup;
    }

    if (ensure_dir(c_output) != 0 || ensure_dir(markup_dir) != 0 || ensure_dir(resources_dir) != 0) {
        LOGE("Failed to create destination directories in %s", c_output);
        error_msg = "Failed to create destination directories";
        goto cleanup;
    }

    m = mobi_init();
    if (!m) {
        LOGE("Failed to initialize MOBIData");
        error_msg = "Failed to initialize libmobi";
        goto cleanup;
    }

    MOBI_RET ret = mobi_load_filename(m, c_input);
    if (ret == MOBI_FILE_ENCRYPTED || mobi_is_encrypted(m)) {
        LOGI("Detected DRM in file: %s", c_input);
        size_t file_ver = mobi_get_fileversion(m);
        fmt = (file_ver >= 8) ? "AZW3" : "MOBI";
        meta_title = mobi_meta_get_title(m);
        meta_author = mobi_meta_get_author(m);
        meta_language = mobi_meta_get_language(m);
        status = "DRM";
        error_msg = "Document is protected by DRM";
        include_meta = 1;
        goto cleanup;
    }

    if (ret != MOBI_SUCCESS) {
        LOGE("mobi_load_filename failed with code %d for %s", ret, c_input);
        error_msg = "Failed to load MOBI/AZW3 file";
        goto cleanup;
    }

    size_t file_ver = mobi_get_fileversion(m);
    fmt = (file_ver >= 8) ? "AZW3" : "MOBI";
    meta_title = mobi_meta_get_title(m);
    meta_author = mobi_meta_get_author(m);
    meta_language = mobi_meta_get_language(m);

    rawml = mobi_init_rawml(m);
    if (!rawml) {
        LOGE("Failed to allocate MOBIRawml");
        error_msg = "Memory allocation failed for rawml";
        goto cleanup;
    }

    ret = mobi_parse_rawml(rawml, m);
    if (ret != MOBI_SUCCESS) {
        LOGE("mobi_parse_rawml failed with code %d", ret);
        error_msg = "Failed to parse MOBI rawml records";
        goto cleanup;
    }

    /* 1. Extract markup parts */
    int part_idx = 0;
    MOBIPart *curr = rawml->markup;
    while (curr != NULL) {
        char part_path[1024];
        int path_len = snprintf(part_path, sizeof(part_path), "%s/markup/part_%04d.html", c_output, part_idx++);
        if (path_len < 0 || (size_t)path_len >= sizeof(part_path)) {
            LOGE("Markup output path exceeds buffer size");
            error_msg = "Output file path is too long";
            goto cleanup;
        }
        if (write_file_data(part_path, curr->data, curr->size) != 0) {
            error_msg = "Failed to write extracted markup file";
            goto cleanup;
        }
        curr = curr->next;
    }

    /* 2. Extract resource parts */
    curr = rawml->resources;
    while (curr != NULL) {
        MOBIFileMeta file_meta = mobi_get_filemeta_by_type(curr->type);
        const char *ext = (file_meta.extension[0] != '\0') ? file_meta.extension : "dat";

        char res_path[1024];
        int path_len = snprintf(res_path, sizeof(res_path), "%s/resources/res_%05zu.%s", c_output, curr->uid, ext);
        if (path_len < 0 || (size_t)path_len >= sizeof(res_path)) {
            LOGE("Resource output path exceeds buffer size");
            error_msg = "Output file path is too long";
            goto cleanup;
        }
        if (write_file_data(res_path, curr->data, curr->size) != 0) {
            error_msg = "Failed to write extracted resource file";
            goto cleanup;
        }

        curr = curr->next;
    }

    /* 3. Extract flow parts (supplementary styles / text if any) */
    if (rawml->flow != NULL) {
        curr = rawml->flow;
        if (curr != NULL) {
            curr = curr->next; /* skip raw concatenated html */
        }
        while (curr != NULL) {
            MOBIFileMeta file_meta = mobi_get_filemeta_by_type(curr->type);
            const char *ext = (file_meta.extension[0] != '\0') ? file_meta.extension : "css";
            char flow_path[1024];
            int path_len = snprintf(flow_path, sizeof(flow_path), "%s/resources/flow_%05zu.%s", c_output, curr->uid, ext);
            if (path_len < 0 || (size_t)path_len >= sizeof(flow_path)) {
                LOGE("Flow output path exceeds buffer size");
                error_msg = "Output file path is too long";
                goto cleanup;
            }
            if (write_file_data(flow_path, curr->data, curr->size) != 0) {
                error_msg = "Failed to write extracted flow file";
                goto cleanup;
            }
            curr = curr->next;
        }
    }

    status = "OK";
    include_meta = 1;

cleanup:
    if (rawml) mobi_free_rawml(rawml);
    if (m) mobi_free(m);

    res = make_result(
        env,
        status,
        fmt,
        include_meta ? meta_title : NULL,
        include_meta ? meta_author : NULL,
        include_meta ? meta_language : NULL,
        error_msg
    );

    free(meta_title);
    free(meta_author);
    free(meta_language);

    if (c_input) (*env)->ReleaseStringUTFChars(env, inputPath, c_input);
    if (c_output) (*env)->ReleaseStringUTFChars(env, outputDir, c_output);

    return res;
}
