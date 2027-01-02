package app.fds.linux;

public final class LinuxNative {
    static { System.loadLibrary("fdslinux"); }
    public static native int[] pair();
    public static native int gate(String exe, int door, String[] args);
    public static native int spawn(String box, int door, String cwd, String[] argv, String[] env, int in, int out, int err);
    public static native int await(int pid);
    public static native int signal(int pid, int sig);
}
