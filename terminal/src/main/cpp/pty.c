#include <jni.h>
#include <stdlib.h>
#include <unistd.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <sys/prctl.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <termios.h>

// Prepare all strings in the parent. The forked process never returns to ART.
static char **strings(JNIEnv *env, jobjectArray input) {
    jsize count = (*env)->GetArrayLength(env, input);
    char **result = calloc(count + 1, sizeof(char *));
    if (!result) return NULL;
    for (jsize i = 0; i < count; ++i) {
        jbyteArray bytes = (*env)->GetObjectArrayElement(env, input, i);
        jsize n = (*env)->GetArrayLength(env, bytes);
        result[i] = calloc(n + 1, 1);
        if (!result[i]) {
            for (int j = 0; j < i; j++) free(result[j]);
            free(result);
            return NULL;
        }
        (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)result[i]);
        (*env)->DeleteLocalRef(env, bytes);
    }
    return result;
}
static void release_strings(char **v) {
    if (v) {
        for (int i=0; v[i]; i++) free(v[i]);
        free(v);
    }
}
JNIEXPORT jlong JNICALL Java_io_nyxchat_terminal_Pty_start(JNIEnv *env, jobject self,
        jobjectArray args, jobjectArray vars) {
    char **argv = strings(env, args);
    char **envp = strings(env, vars);
    int master = -1, slave = -1;
    pid_t pid = -1;
    if (!argv || !envp || !argv[0]) goto done;
    master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0 || grantpt(master) || unlockpt(master)) goto done;
    char path[128];
    if (ptsname_r(master, path, sizeof(path))) goto done;
    slave = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (slave < 0) goto done;
    struct winsize ws = { .ws_row = 30, .ws_col = 88 };
    ioctl(slave, TIOCSWINSZ, &ws);
    pid_t parent = getpid();
    pid = fork();
    if (pid == 0) {
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent || setsid() < 0 ||
            ioctl(slave, TIOCSCTTY, 0) < 0) _exit(126);
        for (int i = 0; i < 3; ++i) if (dup2(slave, i) < 0) _exit(126);
        close(master); close(slave);
        sigset_t set;
        sigemptyset(&set);
        sigprocmask(SIG_SETMASK, &set, NULL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        execve(argv[0], argv, envp);
        _exit(127);
    }
done:
    if (slave >= 0) close(slave);
    release_strings(argv);
    release_strings(envp);
    if (pid < 0) {
        if (master >= 0) close(master);
        return -1;
    }
    return ((jlong)pid << 32) | (unsigned)master;
}
JNIEXPORT jint JNICALL Java_io_nyxchat_terminal_Pty_awaitExit(JNIEnv *env, jobject self, jint pid) {
    int status;
    pid_t r;
    do { r = waitpid(pid, &status, 0); } while (r < 0 && errno == EINTR);
    if (r != pid) return -1;
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
