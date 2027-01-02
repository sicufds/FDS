package app.fds.linuxprobe;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 只做试验：普通应用能不能在自己的文件夹里跑一个完整的 Linux，能不能装工具、编译、运行。结果写进日志。 */
public class Probe extends Activity {
    private File root, libs, tmp;
    @Override protected void onCreate(Bundle b) { super.onCreate(b); new Thread(() -> { try { go(); } catch (Throwable e) { say("ERROR", e.toString()); } say("DONE", ""); }).start(); }
    private void say(String k, String v) { for (String l : v.split("\n")) Log.i("LINUXPROBE", k + " | " + l); }

    private void go() throws Exception {
        root = new File(getFilesDir(), "root"); tmp = new File(getFilesDir(), "tmp"); libs = new File(getApplicationInfo().nativeLibraryDir); root.mkdirs(); tmp.mkdirs();
        say("INFO", "api " + Build.VERSION.SDK_INT + " target " + getApplicationInfo().targetSdkVersion + " abi " + Build.SUPPORTED_ABIS[0]);
        File tar = new File(getFilesDir(), "rootfs.tar.gz");
        try (InputStream i = getAssets().open("rootfs.bin"); OutputStream o = new FileOutputStream(tar)) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); }
        run("unpack", 120, "/system/bin/tar", "-xzf", tar.getPath(), "-C", root.getPath());
        try (Writer w = new FileWriter(new File(root, "etc/resolv.conf"))) { w.write("nameserver 8.8.8.8\nnameserver 10.0.2.3\n"); }
        // 直接运行自己文件夹里的程序：新版系统应当拒绝，旧目标版本的应用应当可以
        run("direct-exec", 10, new File(root, "lib/" + (Build.SUPPORTED_ABIS[0].startsWith("x86") ? "ld-musl-x86_64.so.1" : "ld-musl-aarch64.so.1")).getPath(), "--help");
        linux("hello", 30, "uname -a; id; cat /etc/alpine-release; ls / | tr '\\n' ' '");
        linux("install", 600, "apk add --no-cache gcc musl-dev python3 openjdk17-jdk git 2>&1 | tail -3");
        linux("compile-c", 60, "printf '#include <stdio.h>\\nint main(){puts(\"c ok\");}' > /root/a.c && time gcc /root/a.c -o /root/a && /root/a");
        linux("python", 60, "time python3 -c 'print(sum(i*i for i in range(3000000)))'; python3 -c 'import subprocess;print(subprocess.check_output([\"echo\",\"child ok\"]))'");
        linux("java", 120, "printf 'class A{public static void main(String[] a){System.out.println(\"java ok\");}}' > /root/A.java && cd /root && time javac A.java && java A");
        linux("git", 60, "cd /root && git init -q r && cd r && echo 1 > f && git add f && git -c user.name=a -c user.email=a@b commit -qm x && git log --oneline");
        // 隔离：看不到别的应用，也碰不到系统
        linux("isolation", 30, "ls /data/data/com.android.settings 2>&1; pm list packages 2>&1 | head -2; cat /proc/1/cmdline 2>&1 | head -c 80");
        run("size", 30, "/system/bin/du", "-sm", root.getPath());
    }

    private void linux(String name, int seconds, String command) throws Exception {
        run(name, seconds, new File(libs, "libproot.so").getPath(), "--kill-on-exit", "--link2symlink", "-0", "-r", root.getPath(), "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
            "/bin/sh", "-lc", command);
    }

    private void run(String name, int seconds, String... cmd) {
        long t = System.nanoTime();
        try {
            ProcessBuilder p = new ProcessBuilder(cmd).redirectErrorStream(true); Map<String, String> e = p.environment(); e.clear();
            e.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"); e.put("HOME", "/root"); e.put("LANG", "C.UTF-8"); e.put("TMPDIR", "/tmp");
            e.put("LD_LIBRARY_PATH", libs.getPath()); e.put("PROOT_LOADER", new File(libs, "libloader.so").getPath()); e.put("PROOT_TMP_DIR", tmp.getPath());
            Process q = p.start(); q.getOutputStream().close(); ByteArrayOutputStream o = new ByteArrayOutputStream();
            Thread r = new Thread(() -> { try { byte[] a = new byte[8192]; int n; while ((n = q.getInputStream().read(a)) > 0) o.write(a, 0, n); } catch (IOException x) { } }); r.start();
            boolean ended = q.waitFor(seconds, TimeUnit.SECONDS); if (!ended) q.destroyForcibly(); r.join(1000);
            String s = o.toString(); say(name, "exit " + (ended ? "" + q.exitValue() : "timeout") + " in " + (System.nanoTime() - t) / 1_000_000 + " ms\n" + (s.length() > 1500 ? s.substring(0, 1500) : s));
        } catch (Exception x) { say(name, "could not start: " + x.getMessage()); }
    }
}
