/*
 * nezha_ringd - Lightweight blocking daemon for Xiaomi 17 Ultra focus ring mapping
 *
 * Design invariants:
 *   - Dynamically locates "maxic, focus_ring_bridge" in /proc/bus/input/devices.
 *   - Uses blocking kernel read() on struct input_event (0% CPU when idle, zero sleep polling).
 *   - ZERO log listeners; camera yield & screen off are driven externally by NezhaControl.
 *   - Parses EV_REL value as signed 32-bit int32_t and emits every step for fast multi-detent turns.
 *   - Dynamically queries `wm size` for scroll coordinates (never hardcodes fixed center coordinates).
 */
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

static volatile sig_atomic_t g_running = 1;

static void handle_signal(int sig) {
    (void)sig;
    g_running = 0;
}

static int find_ring_event_path(char *out_path, size_t out_size) {
    FILE *fp = fopen("/proc/bus/input/devices", "r");
    if (!fp) {
        return -1;
    }
    char line[512];
    int matched = 0;
    while (fgets(line, sizeof(line), fp)) {
        if (line[0] == '\n' || line[0] == '\r') {
            matched = 0;
            continue;
        }
        if (strncmp(line, "N: Name=", 8) == 0) {
            if (strstr(line, "maxic, focus_ring_bridge") != NULL ||
                strstr(line, "focus_ring_bridge") != NULL) {
                matched = 1;
            }
        } else if (matched && strncmp(line, "H: Handlers=", 12) == 0) {
            char *ev = strstr(line, "event");
            if (ev) {
                char *end = ev + 5;
                while (*end >= '0' && *end <= '9') {
                    end++;
                }
                size_t len = (size_t)(end - ev);
                if (len > 5 && len < 16) {
                    char evname[20];
                    memcpy(evname, ev, len);
                    evname[len] = '\0';
                    snprintf(out_path, out_size, "/dev/input/%s", evname);
                    fclose(fp);
                    return 0;
                }
            }
        }
    }
    fclose(fp);
    return -1;
}

static int query_screen_size(int *out_w, int *out_h) {
    FILE *pipe = popen("wm size 2>/dev/null", "r");
    if (!pipe) {
        return -1;
    }
    char line[256];
    int found = 0;
    int w = 0;
    int h = 0;
    while (fgets(line, sizeof(line), pipe)) {
        int tw = 0;
        int th = 0;
        if (sscanf(line, "Override size: %dx%d", &tw, &th) == 2 && tw > 0 && th > 0) {
            w = tw;
            h = th;
            found = 1;
        } else if (!found && sscanf(line, "Physical size: %dx%d", &tw, &th) == 2 && tw > 0 && th > 0) {
            w = tw;
            h = th;
            found = 1;
        }
    }
    pclose(pipe);
    if (!found) {
        return -1;
    }
    *out_w = w;
    *out_h = h;
    return 0;
}

static void run_input_cmd(const char *cmd) {
    int rc = system(cmd);
    (void)rc;
}

static void dispatch_step(const char *mode, int32_t delta, int cx, int cy, int span_y) {
    int steps = delta < 0 ? -delta : delta;
    if (steps > 12) {
        steps = 12;
    }
    int positive = delta > 0;
    if (strcmp(mode, "volume") == 0) {
        const char *key = positive ? "input keyevent 24" : "input keyevent 25";
        for (int i = 0; i < steps; i++) {
            run_input_cmd(key);
        }
    } else if (strcmp(mode, "scroll") == 0) {
        int y1 = cy;
        int y2 = positive ? (cy - span_y) : (cy + span_y);
        if (y2 < 10) {
            y2 = 10;
        }
        char cmd[128];
        snprintf(cmd, sizeof(cmd), "input swipe %d %d %d %d 90", cx, y1, cx, y2);
        for (int i = 0; i < steps; i++) {
            run_input_cmd(cmd);
        }
    } else if (strcmp(mode, "brightness") == 0) {
        const char *key = positive ? "input keyevent 221" : "input keyevent 220";
        for (int i = 0; i < steps; i++) {
            run_input_cmd(key);
        }
    }
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <volume|scroll|brightness|probe>\n", argv[0]);
        return 2;
    }
    const char *mode = argv[1];
    char dev_path[64];

    if (strcmp(mode, "probe") == 0) {
        if (find_ring_event_path(dev_path, sizeof(dev_path)) == 0) {
            printf("%s\n", dev_path);
            return 0;
        }
        return 1;
    }

    if (strcmp(mode, "volume") != 0 &&
        strcmp(mode, "scroll") != 0 &&
        strcmp(mode, "brightness") != 0) {
        fprintf(stderr, "[nezha_ringd] Unknown mode: %s\n", mode);
        return 2;
    }

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);

    if (find_ring_event_path(dev_path, sizeof(dev_path)) != 0) {
        fprintf(stderr, "[nezha_ringd] Focus ring input device not found\n");
        return 1;
    }

    int screen_w = 1200;
    int screen_h = 2608;
    if (strcmp(mode, "scroll") == 0) {
        if (query_screen_size(&screen_w, &screen_h) != 0) {
            fprintf(stderr, "[nezha_ringd] Failed to query dynamic wm size\n");
            return 1;
        }
    }
    int cx = screen_w / 2;
    int cy = screen_h / 2;
    int span_y = screen_h / 6;
    if (span_y < 120) {
        span_y = 120;
    }

    int fd = open(dev_path, O_RDONLY);
    if (fd < 0) {
        fprintf(stderr, "[nezha_ringd] Failed to open %s: %s\n", dev_path, strerror(errno));
        return 1;
    }

    struct input_event ev;
    while (g_running) {
        ssize_t n = read(fd, &ev, sizeof(ev));
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            break;
        }
        if ((size_t)n != sizeof(ev)) {
            continue;
        }
        if (ev.type != EV_REL) {
            continue;
        }
        if (ev.code != REL_WHEEL && ev.code != REL_DIAL && ev.code != REL_HWHEEL && ev.code != REL_X && ev.code != REL_Y) {
            continue;
        }
        int32_t delta = (int32_t)ev.value;
        if (delta == 0) {
            continue;
        }
        dispatch_step(mode, delta, cx, cy, span_y);
    }

    close(fd);
    return 0;
}
