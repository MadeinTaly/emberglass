// app/jni/uvcraw.c against a fake usbfs: bulk URBs that deliver patterned frames, can go silent and can vanish.
// A hang (a URB nobody cancelled) ends the test through alarm().
#undef NDEBUG
#include <sys/ioctl.h>
#include <assert.h>
#include <errno.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <linux/usbdevice_fs.h>

#define FRAME 4096
static struct { struct usbdevfs_urb *u; int cancelled; } queue[64];
static int queued, sent, frame_id;
static volatile int silent, gone, slow;
static pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;

static int fake_ioctl(int fd, unsigned long req, ...) {
    va_list a;
    va_start(a, req);
    void *arg = va_arg(a, void *);
    va_end(a);
    (void) fd;
    if (gone) { errno = ENODEV; return -1; }
    if (req == USBDEVFS_SUBMITURB) {
        if (slow) usleep(200);   // widens the race with stop()
        pthread_mutex_lock(&m);
        queue[queued].u = arg;
        queue[queued++].cancelled = 0;
        pthread_mutex_unlock(&m);
        return 0;
    }
    if (req == USBDEVFS_DISCARDURB) {
        pthread_mutex_lock(&m);
        for (int i = 0; i < queued; i++) if (queue[i].u == arg) queue[i].cancelled = 1;
        pthread_mutex_unlock(&m);
        return 0;
    }
    while (!gone) {   // USBDEVFS_REAPURB
        pthread_mutex_lock(&m);
        int k = 0;
        while (k < queued && !queue[k].cancelled && silent) k++;
        if (k < queued) {
            struct usbdevfs_urb *u = queue[k].u;
            int cancelled = queue[k].cancelled;
            queued--;
            memmove(queue + k, queue + k + 1, (queued - k) * sizeof(queue[0]));
            pthread_mutex_unlock(&m);
            u->status = cancelled ? -ENOENT : 0;
            u->actual_length = 0;
            if (!cancelled) {
                unsigned char *b = u->buffer;
                int n = u->buffer_length - 2;
                if (n > FRAME - sent) n = FRAME - sent;
                memset(b + 2, 0x5a, n);
                sent += n;
                b[0] = 2;
                b[1] = frame_id | (sent == FRAME ? 2 : 0);
                if (sent == FRAME) { sent = 0; frame_id ^= 1; }
                u->actual_length = n + 2;
            }
            *(struct usbdevfs_urb **) arg = u;
            return 0;
        }
        pthread_mutex_unlock(&m);
        usleep(100);
    }
    errno = ENODEV;
    return -1;
}

#define ioctl fake_ioctl
#include "../app/jni/uvcraw.c"

static void *reader(void *frames) {
    static unsigned char d[FRAME];
    while (read_frame(d) == FRAME) {
        assert(d[0] == 0x5a && d[FRAME - 1] == 0x5a);
        ++*(int *) frames;
    }
    return NULL;
}

int main(void) {
    int frames = 0;
    alarm(50);
    for (int i = 0; i < 1500; i++) {
        queued = sent = frame_id = silent = gone = slow = 0;
        assert(Java_app_emberglass_Uvc_start(0, 0, 1, 0x81, 0, 1024, FRAME) == 0);
        slow = 1;
        pthread_t t;
        pthread_create(&t, NULL, reader, &frames);
        usleep(rand() % 1500);
        silent = i % 3 == 1;
        if (i % 5 == 4) gone = 1;
        else Java_app_emberglass_Uvc_stop(0, 0);
        pthread_join(t, NULL);
        assert(g_fd == -1);
        if (!gone) assert(g_inflight == 0 && !g_ready);
    }
    assert(frames > 100);
    puts("uvcraw ok");
    return 0;
}
