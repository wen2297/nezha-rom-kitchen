/*
 * nezha_touchctl - Static ARM64 helper for Xiaomi 17 Ultra (nezha) touch tuning
 *
 * Commands:
 *   auto | 300 | eco     Set touch sampling rate mode
 *   wet <0|1>            Toggle wet-hand touch mode
 *   edge <0..3>          Set edge palm-rejection sensitivity level
 *   status               Probe available touch sysfs/proc nodes
 */
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int write_node(const char *path, const char *value) {
    FILE *fp = fopen(path, "w");
    if (!fp) {
        return -1;
    }
    int rc = 0;
    if (fprintf(fp, "%s\n", value) < 0) {
        rc = -1;
    }
    if (fclose(fp) != 0) {
        rc = -1;
    }
    return rc;
}

static int parse_strict_range(const char *arg, long min_val, long max_val, long *out) {
    if (!arg || arg[0] == '\0') {
        return -1;
    }
    if (arg[0] == '+' || arg[0] == '-') {
        return -1;
    }
    errno = 0;
    char *end = NULL;
    long v = strtol(arg, &end, 10);
    if (errno == ERANGE || end == arg || *end != '\0') {
        return -1;
    }
    if (v < min_val || v > max_val) {
        return -1;
    }
    *out = v;
    return 0;
}

static int try_write_candidates(const char *const *paths, size_t count, const char *val) {
    for (size_t i = 0; i < count; i++) {
        if (access(paths[i], W_OK) == 0 && write_node(paths[i], val) == 0) {
            printf("[OK] %s <- %s\n", paths[i], val);
            return 0;
        }
    }
    return -1;
}

static int apply_rate_mode(const char *mode) {
    static const char *const RATE_NODES[] = {
        "/sys/class/touch/touch_dev/bump_sample_rate",
        "/sys/class/touch/touch_dev/touch_active_mode",
        "/proc/tp_game_mode",
    };
    const char *val = NULL;
    if (strcmp(mode, "auto") == 0) {
        val = "0";
    } else if (strcmp(mode, "300") == 0) {
        val = "1";
    } else if (strcmp(mode, "eco") == 0) {
        val = "2";
    } else {
        fprintf(stderr, "[nezha_touchctl] Unknown rate mode: %s (expected auto|300|eco)\n", mode);
        return 2;
    }

    if (try_write_candidates(RATE_NODES, sizeof(RATE_NODES) / sizeof(RATE_NODES[0]), val) != 0) {
        fprintf(stderr, "[nezha_touchctl] No writable touch rate node available\n");
        return 1;
    }
    return 0;
}

static int apply_wet_mode(const char *arg) {
    static const char *const WET_NODES[] = {
        "/sys/class/touch/touch_dev/wet_mode",
        "/sys/class/touch/touch_dev/palm_sensor",
    };
    long val = 0;
    if (parse_strict_range(arg, 0, 1, &val) != 0) {
        fprintf(stderr, "[nezha_touchctl] Invalid wet value: %s (expected 0..1)\n", arg ? arg : "");
        return 2;
    }
    char buf[8];
    snprintf(buf, sizeof(buf), "%ld", val);
    if (try_write_candidates(WET_NODES, sizeof(WET_NODES) / sizeof(WET_NODES[0]), buf) != 0) {
        fprintf(stderr, "[nezha_touchctl] No writable wet-hand node available\n");
        return 1;
    }
    return 0;
}

static int apply_edge_level(const char *arg) {
    static const char *const EDGE_NODES[] = {
        "/sys/class/touch/touch_dev/touch_edge_filter",
        "/sys/class/touch/touch_dev/grip_mode",
    };
    long val = 0;
    if (parse_strict_range(arg, 0, 3, &val) != 0) {
        fprintf(stderr, "[nezha_touchctl] Invalid edge value: %s (expected 0..3)\n", arg ? arg : "");
        return 2;
    }
    char buf[8];
    snprintf(buf, sizeof(buf), "%ld", val);
    if (try_write_candidates(EDGE_NODES, sizeof(EDGE_NODES) / sizeof(EDGE_NODES[0]), buf) != 0) {
        fprintf(stderr, "[nezha_touchctl] No writable edge filter node available\n");
        return 1;
    }
    return 0;
}

static int print_status(void) {
    static const char *const CHECK_NODES[] = {
        "/sys/class/touch/touch_dev/bump_sample_rate",
        "/sys/class/touch/touch_dev/touch_active_mode",
        "/sys/class/touch/touch_dev/wet_mode",
        "/sys/class/touch/touch_dev/touch_edge_filter",
        "/proc/tp_game_mode",
    };
    for (size_t i = 0; i < sizeof(CHECK_NODES) / sizeof(CHECK_NODES[0]); i++) {
        printf("%s exists=%d writable=%d\n",
               CHECK_NODES[i],
               access(CHECK_NODES[i], F_OK) == 0 ? 1 : 0,
               access(CHECK_NODES[i], W_OK) == 0 ? 1 : 0);
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <auto|300|eco|wet <0|1>|edge <0..3>|status>\n", argv[0]);
        return 2;
    }
    const char *cmd = argv[1];
    if (strcmp(cmd, "status") == 0) {
        return print_status();
    }
    if (strcmp(cmd, "wet") == 0) {
        if (argc < 3) {
            fprintf(stderr, "[nezha_touchctl] Missing argument for wet (expected 0..1)\n");
            return 2;
        }
        return apply_wet_mode(argv[2]);
    }
    if (strcmp(cmd, "edge") == 0) {
        if (argc < 3) {
            fprintf(stderr, "[nezha_touchctl] Missing argument for edge (expected 0..3)\n");
            return 2;
        }
        return apply_edge_level(argv[2]);
    }
    return apply_rate_mode(cmd);
}
