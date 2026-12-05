/*
 * RuneDroid's sound device for ALSA: "pcm.x { type runedroid file "/tmp/runedroid-audio.fifo" }".
 *
 * Writes 48 kHz stereo 16-bit audio into the named pipe the app reads and plays through Android
 * (AudioBridge), and tells the game truthfully how much of it is still waiting there. ALSA's
 * "file" plugin on the "null" device said every sample was played the moment it was written; the
 * game (whose sound player only writes as much as it thinks there's room for) then kept writing
 * its whole buffer, blocked on the full pipe while holding its sound lock, and stalled the game
 * loop with it: "lagging a lot with sound on".
 *
 * Played = taken out of the pipe by the app (written minus what's still in it, FIONREAD). The
 * pipe is made big enough for the whole buffer, so a write never waits. Without "file" (sound
 * off) it plays silence at real speed: the game doesn't make sound faster than real time either.
 * Polls wake every 5 ms from a timer (the pipe itself would always look writable).
 *
 * Built into the environment by rootfs/inside.sh; start-runelite.sh uses it when it's there.
 */
#define _GNU_SOURCE
#include <alsa/asoundlib.h>
#include <alsa/pcm_external.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>

#define RATE 48000
#define CHANNELS 2
#define FRAME_BYTES 4
#define WAKE_NS 5000000L /* 5 ms */
#define PIPE_WANT (1024 * 1024)

typedef struct {
    snd_pcm_ioplug_t io;
    int fd;           /* the pipe, or -1: silence at real speed */
    int timer;        /* timerfd that wakes polls */
    int pipe_bytes;   /* the pipe's size: the buffer never gets bigger */
    uint64_t written; /* frames written since prepare */
    uint64_t left;    /* frames from before prepare still in the pipe then */
    struct timespec t0; /* start, for silence at real speed */
    int running;
} rd_t;

static uint64_t ns_since(const struct timespec *t0) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t) (now.tv_sec - t0->tv_sec) * 1000000000ull + (uint64_t) now.tv_nsec - (uint64_t) t0->tv_nsec;
}

static uint64_t queued_frames(rd_t *rd) {
    int q = 0;
    if (rd->fd < 0 || ioctl(rd->fd, FIONREAD, &q) < 0 || q < 0) return 0;
    return (uint64_t) q / FRAME_BYTES;
}

/* Frames of this stream played (taken by the app, or due by the clock), never more than written. */
static uint64_t played(rd_t *rd) {
    uint64_t p;
    if (rd->fd >= 0) {
        uint64_t in_pipe = queued_frames(rd), total = rd->left + rd->written;
        p = total > in_pipe ? total - in_pipe : 0;
    } else {
        p = rd->running ? ns_since(&rd->t0) * RATE / 1000000000ull : 0;
    }
    return p < rd->written ? p : rd->written;
}

static int rd_start(snd_pcm_ioplug_t *io) {
    rd_t *rd = io->private_data;
    clock_gettime(CLOCK_MONOTONIC, &rd->t0);
    rd->running = 1;
    struct itimerspec it = {{0, WAKE_NS}, {0, WAKE_NS}};
    timerfd_settime(rd->timer, 0, &it, NULL);
    return 0;
}

static int rd_stop(snd_pcm_ioplug_t *io) {
    rd_t *rd = io->private_data;
    rd->running = 0;
    struct itimerspec off = {{0, 0}, {0, 0}};
    timerfd_settime(rd->timer, 0, &off, NULL);
    return 0;
}

static int rd_prepare(snd_pcm_ioplug_t *io) {
    rd_t *rd = io->private_data;
    rd->left = queued_frames(rd);
    rd->written = 0;
    rd->running = 0;
    return 0;
}

static snd_pcm_sframes_t rd_pointer(snd_pcm_ioplug_t *io) {
    rd_t *rd = io->private_data;
    return (snd_pcm_sframes_t) (played(rd) % io->buffer_size);
}

static snd_pcm_sframes_t rd_transfer(snd_pcm_ioplug_t *io, const snd_pcm_channel_area_t *areas,
                                     snd_pcm_uframes_t offset, snd_pcm_uframes_t size) {
    rd_t *rd = io->private_data;
    if (rd->fd >= 0) {
        const char *p = (const char *) areas[0].addr + (areas[0].first + areas[0].step * offset) / 8;
        size_t left = size * FRAME_BYTES;
        while (left > 0) {
            ssize_t n = write(rd->fd, p, left);
            if (n < 0) {
                if (errno == EINTR) continue;
                return -EIO; /* the app closed its end */
            }
            p += n;
            left -= (size_t) n;
        }
    }
    rd->written += size;
    return (snd_pcm_sframes_t) size;
}

static int rd_poll_revents(snd_pcm_ioplug_t *io, struct pollfd *pfd, unsigned int nfds, unsigned short *revents) {
    rd_t *rd = io->private_data;
    uint64_t ticks;
    (void) nfds;
    if (pfd[0].revents & POLLIN) {
        while (read(rd->timer, &ticks, sizeof ticks) == sizeof ticks) {}
        *revents = POLLOUT; /* ALSA checks there's room itself and polls again if not */
    } else {
        *revents = 0;
    }
    return 0;
}

static snd_pcm_sframes_t rd_delay_frames(rd_t *rd) {
    return (snd_pcm_sframes_t) (rd->written - played(rd));
}

static int rd_delay(snd_pcm_ioplug_t *io, snd_pcm_sframes_t *delayp) {
    *delayp = rd_delay_frames(io->private_data);
    return 0;
}

static int rd_close(snd_pcm_ioplug_t *io) {
    rd_t *rd = io->private_data;
    if (rd->fd >= 0) close(rd->fd);
    if (rd->timer >= 0) close(rd->timer);
    free(rd);
    return 0;
}

static const snd_pcm_ioplug_callback_t callbacks = {
    .start = rd_start,
    .stop = rd_stop,
    .prepare = rd_prepare,
    .pointer = rd_pointer,
    .transfer = rd_transfer,
    .poll_revents = rd_poll_revents,
    .delay = rd_delay,
    .close = rd_close,
};

static int set_constraints(rd_t *rd) {
    snd_pcm_ioplug_t *io = &rd->io;
    /* mmap too: ALSA's rate converter (in front of it, "plug") writes that way; ioplug emulates it. */
    static const unsigned int access[] = {SND_PCM_ACCESS_RW_INTERLEAVED, SND_PCM_ACCESS_MMAP_INTERLEAVED};
    static const unsigned int formats[] = {SND_PCM_FORMAT_S16_LE};
    int err;
    if ((err = snd_pcm_ioplug_set_param_list(io, SND_PCM_IOPLUG_HW_ACCESS, 2, access)) < 0 ||
        (err = snd_pcm_ioplug_set_param_list(io, SND_PCM_IOPLUG_HW_FORMAT, 1, formats)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(io, SND_PCM_IOPLUG_HW_CHANNELS, CHANNELS, CHANNELS)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(io, SND_PCM_IOPLUG_HW_RATE, RATE, RATE)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(io, SND_PCM_IOPLUG_HW_PERIOD_BYTES, 256 * FRAME_BYTES, 16384 * FRAME_BYTES)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(io, SND_PCM_IOPLUG_HW_BUFFER_BYTES, 1024 * FRAME_BYTES, rd->pipe_bytes)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(io, SND_PCM_IOPLUG_HW_PERIODS, 2, 64)) < 0)
        return err;
    return 0;
}

SND_PCM_PLUGIN_DEFINE_FUNC(runedroid) {
    snd_config_iterator_t i, next;
    const char *file = NULL;
    rd_t *rd;
    int err;
    (void) root;

    if (stream != SND_PCM_STREAM_PLAYBACK) {
        SNDERR("runedroid: playback only");
        return -EINVAL;
    }
    snd_config_for_each(i, next, conf) {
        snd_config_t *n = snd_config_iterator_entry(i);
        const char *id;
        if (snd_config_get_id(n, &id) < 0) continue;
        if (!strcmp(id, "comment") || !strcmp(id, "type") || !strcmp(id, "hint")) continue;
        if (!strcmp(id, "file")) {
            if (snd_config_get_string(n, &file) < 0) {
                SNDERR("runedroid: file must be a string");
                return -EINVAL;
            }
            continue;
        }
        SNDERR("runedroid: unknown field %s", id);
        return -EINVAL;
    }

    rd = calloc(1, sizeof *rd);
    if (!rd) return -ENOMEM;
    rd->fd = -1;
    rd->pipe_bytes = PIPE_WANT;
    if (file && *file) {
        rd->fd = open(file, O_WRONLY | O_CLOEXEC); /* waits for the app to open its end */
        if (rd->fd < 0) {
            err = -errno;
            SNDERR("runedroid: can't open %s", file);
            free(rd);
            return err;
        }
        int got = fcntl(rd->fd, F_SETPIPE_SZ, PIPE_WANT);
        if (got < 0) got = fcntl(rd->fd, F_GETPIPE_SZ);
        if (got > 0) rd->pipe_bytes = got; /* the buffer fits in the pipe: writes never wait */
    }
    rd->timer = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    if (rd->timer < 0) {
        err = -errno;
        if (rd->fd >= 0) close(rd->fd);
        free(rd);
        return err;
    }

    rd->io.version = SND_PCM_IOPLUG_VERSION;
    rd->io.name = "RuneDroid";
    rd->io.callback = &callbacks;
    rd->io.private_data = rd;
    rd->io.poll_fd = rd->timer;
    rd->io.poll_events = POLLIN;
    rd->io.mmap_rw = 0;

    err = snd_pcm_ioplug_create(&rd->io, name, stream, mode);
    if (err < 0) {
        if (rd->fd >= 0) close(rd->fd);
        close(rd->timer);
        free(rd);
        return err;
    }
    if ((err = set_constraints(rd)) < 0) {
        snd_pcm_ioplug_delete(&rd->io);
        return err;
    }
    *pcmp = rd->io.pcm;
    return 0;
}

SND_PCM_PLUGIN_SYMBOL(runedroid);
