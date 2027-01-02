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
    private File root, libs, tmp; private String box;
    private static boolean started;
    @Override protected void onCreate(Bundle b) { super.onCreate(b); if (started) return; started = true; new Thread(() -> { try { go(); } catch (Throwable e) { say("ERROR", e.toString()); } say("DONE", ""); }).start(); }
    private void say(String k, String v) { for (String l : v.split("\n")) Log.i("LINUXPROBE", k + " | " + l); }

    private void go() throws Exception {
        root = new File(getFilesDir(), "root"); tmp = new File(getFilesDir(), "tmp"); libs = new File(getApplicationInfo().nativeLibraryDir); root.mkdirs(); tmp.mkdirs();
        say("INFO", "api " + Build.VERSION.SDK_INT + " target " + getApplicationInfo().targetSdkVersion + " abi " + Build.SUPPORTED_ABIS[0]);
        File tar = new File(getFilesDir(), "rootfs.tar.gz");
        try (InputStream i = getAssets().open("rootfs.bin"); OutputStream o = new FileOutputStream(tar)) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); }
        run("unpack", 120, "/system/bin/tar", "-xzf", tar.getPath(), "-C", root.getPath());
        try (Writer w = new FileWriter(new File(root, "etc/resolv.conf"))) { w.write("nameserver 8.8.8.8\nnameserver 10.0.2.3\n"); }
        if (new File(root, "usr/bin/apt-get").exists()) { packages(); return; }
        isolated();
        // 直接运行自己文件夹里的程序：新版系统应当拒绝，旧目标版本的应用应当可以
        run("direct-exec", 10, new File(root, "lib/" + (Build.SUPPORTED_ABIS[0].startsWith("x86") ? "ld-musl-x86_64.so.1" : "ld-musl-aarch64.so.1")).getPath(), "--help");
        linux("hello", 30, "uname -a; id; cat /etc/alpine-release; ls / | tr '\\n' ' '");
        linux("install", 600, "apk add --no-cache gcc musl-dev python3 openjdk17-jdk git > /root/log 2>&1; grep -i error /root/log; tail -2 /root/log; df -h /root | tail -1");
        linux("compile-c", 60, "printf '#include <stdio.h>\\nint main(){puts(\"c ok\");}' > /root/a.c && time gcc /root/a.c -o /root/a && /root/a");
        linux("python", 60, "time python3 -c 'print(sum(i*i for i in range(3000000)))'; python3 -c 'import subprocess;print(subprocess.check_output([\"echo\",\"child ok\"]))'");
        linux("java", 120, "printf 'class A{public static void main(String[] a){System.out.println(\"java ok\");}}' > /root/A.java && cd /root && time javac A.java && java A");
        linux("git", 60, "cd /root && git init -q r && cd r && echo 1 > f && git add f && git -c user.name=a -c user.email=a@b commit -qm x && git log --oneline");
        // 同一个应用身份下，里面的程序能不能碰到应用自己的秘密
        File secret = new File(getDataDir(), "shared_prefs/secret.xml"); secret.getParentFile().mkdirs(); try (Writer w = new FileWriter(secret)) { w.write("FDS-SECRET"); }
        try (InputStream i = getAssets().open("attack.bin"); OutputStream o = new FileOutputStream(new File(root, "root/attack.c"))) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); }
        linux("attack-build", 60, "gcc -O2 -w -pthread /root/attack.c -o /root/attack && echo built");
        for (String mode : new String[]{"off", "on"}) { box = mode; linux("attack-box-" + mode, 240, "/root/attack " + secret.getPath()); }
        linux("boxed-work", 60, "cd /root && gcc a.c -o a2 && ./a2 && java A && python3 -c 'print(1+1)' && git -C r log --oneline && (wget -q -O - http://example.com | head -c 15) && mkdir -p /tmp/z && mv /tmp/z /root/z2 && rmdir /root/z2 && echo moved");
        box = null;
        // 隔离：看不到别的应用，也碰不到系统
        linux("isolation", 30, "ls /data/data/com.android.settings 2>&1; pm list packages 2>&1 | head -2; cat /proc/1/cmdline 2>&1 | head -c 80");
        run("size", 30, "/system/bin/du", "-sm", root.getPath());
    }

    /** 安装包这条线：拿自己的安装包拆开、改、重新打包，用当场生成的测试钥匙签名。 */
    private void packages() throws Exception {
        try (InputStream i = new FileInputStream(getPackageCodePath()); OutputStream o = new FileOutputStream(new File(root, "root/self.apk"))) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); }
        linux("hello", 30, "uname -m; head -2 /etc/os-release");
        linux("install", 900, "export DEBIAN_FRONTEND=noninteractive; O='-o APT::Sandbox::User=root -o Acquire::Retries=3'; apt-get $O update 2>&1 | tail -2; apt-get $O install -y --no-install-recommends openjdk-17-jdk-headless apktool apksigner zipalign aapt 2>&1 | tail -4");
        linux("decompile", 300, "cd /root && apktool d -f self.apk -o out 2>&1 | tail -6; ls out; ls out/smali/app/fds/linuxprobe");
        linux("rebuild", 300, "cd /root && sed -i 's/FDS Linux Probe/Rebuilt On Phone/' out/res/values/strings.xml && apktool b --use-aapt2 out -o new.apk 2>&1 | tail -6; ls -l new.apk");
        linux("sign", 120, "cd /root && keytool -genkeypair -keystore test.jks -storepass testtest -alias t -keyalg RSA -validity 30 -dname CN=test 2>&1 | tail -1; zipalign -f 4 new.apk a.apk && apksigner sign --ks test.jks --ks-pass pass:testtest --out done.apk a.apk && apksigner verify --print-certs done.apk | head -2; aapt dump badging done.apk | grep -i label");
        run("size", 30, "/system/bin/du", "-sm", root.getPath());
    }

    /** 隔离进程还剩下哪些能力。文件和连接都由这边打开再交过去。 */
    private void isolated() throws Exception {
        File secret = new File(getDataDir(), "shared_prefs/secret.xml"); secret.getParentFile().mkdirs(); try (Writer w = new FileWriter(secret)) { w.write("FDS-SECRET"); }
        final java.util.concurrent.BlockingQueue<android.os.IBinder> got = new java.util.concurrent.LinkedBlockingQueue<>();
        android.content.ServiceConnection link = new android.content.ServiceConnection() { public void onServiceConnected(android.content.ComponentName n, android.os.IBinder b) { got.add(b); } public void onServiceDisconnected(android.content.ComponentName n) { say("isolated", "process died"); } };
        bindService(new android.content.Intent(this, Iso.class), link, BIND_AUTO_CREATE); android.os.IBinder b = got.poll(20, TimeUnit.SECONDS); if (b == null) { say("isolated", "did not start"); return; }
        android.os.ParcelFileDescriptor net = null; try { net = android.os.ParcelFileDescriptor.fromSocket(new java.net.Socket("example.com", 80)); } catch (Exception x) { say("isolated", "no network here: " + x); }
        android.os.ParcelFileDescriptor[] f = { android.os.ParcelFileDescriptor.open(root, android.os.ParcelFileDescriptor.MODE_READ_ONLY), android.os.ParcelFileDescriptor.open(new File(root, "bin/busybox"), android.os.ParcelFileDescriptor.MODE_READ_ONLY),
            android.os.ParcelFileDescriptor.open(new File(tmp, "w"), android.os.ParcelFileDescriptor.MODE_READ_WRITE | android.os.ParcelFileDescriptor.MODE_CREATE), net };
        android.os.Parcel in = android.os.Parcel.obtain(), out = android.os.Parcel.obtain(); for (android.os.ParcelFileDescriptor p : f) { in.writeInt(p == null ? 0 : 1); if (p != null) p.writeToParcel(in, 0); }
        in.writeInt(android.os.Process.myPid()); in.writeString(libs.getPath()); in.writeString(secret.getPath());
        try { b.transact(1, in, out, 0); say("isolated", out.readString()); } catch (Exception x) { say("isolated", "call failed: " + x); } unbindService(link);
    }

    private void linux(String name, int seconds, String command) throws Exception {
        List<String> l = new ArrayList<>();
        if (box != null) Collections.addAll(l, new File(libs, "libbox.so").getPath(), root.getPath() + ":" + tmp.getPath() + ":/dev/null:/dev/zero:/dev/full:/dev/random:/dev/urandom:/dev/tty:/dev/ptmx:/dev/pts:/proc", libs.getPath() + ":/system:/apex:/vendor:/linkerconfig:/dev/__properties__:/sys", "--");
        Collections.addAll(l, new File(libs, "libproot.so").getPath(), "--kill-on-exit", "--link2symlink", "-0", "-r", root.getPath(), "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
            "/bin/sh", "-lc", command);
        run(name, seconds, l.toArray(new String[0]));
    }

    private void run(String name, int seconds, String... cmd) {
        long t = System.nanoTime();
        try {
            ProcessBuilder p = new ProcessBuilder(cmd).redirectErrorStream(true); Map<String, String> e = p.environment(); e.clear();
            e.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"); e.put("HOME", "/root"); e.put("LANG", "C.UTF-8"); e.put("TMPDIR", "/tmp");
            if (box != null) { e.put("BOX_SAY", "1"); if (box.equals("off")) e.put("BOX_OFF", "1"); } e.put("LD_LIBRARY_PATH", libs.getPath()); e.put("PROOT_LOADER", new File(libs, "libloader.so").getPath()); e.put("PROOT_TMP_DIR", tmp.getPath());
            Process q = p.start(); q.getOutputStream().close(); ByteArrayOutputStream o = new ByteArrayOutputStream();
            Thread r = new Thread(() -> { try { byte[] a = new byte[8192]; int n; while ((n = q.getInputStream().read(a)) > 0) o.write(a, 0, n); } catch (IOException x) { } }); r.start();
            boolean ended = q.waitFor(seconds, TimeUnit.SECONDS); if (!ended) q.destroyForcibly(); r.join(1000);
            String s = o.toString(); say(name, "exit " + (ended ? "" + q.exitValue() : "timeout") + " in " + (System.nanoTime() - t) / 1_000_000 + " ms\n" + (s.length() > 1500 ? s.substring(0, 1500) : s));
        } catch (Exception x) { say(name, "could not start: " + x.getMessage()); }
    }
}
