package app.fds.linuxprobe;

import android.app.Activity;
import android.content.*;
import android.os.*;
import android.util.Log;
import app.fds.linux.LinuxNative;
import java.io.*;
import java.util.concurrent.*;

/** 只做试验：同一个应用里，隔离进程加管家能不能跑完整的 Linux。结果写进日志。 */
public class Probe extends Activity {
    private static boolean started; private File root; private IBinder iso; private String proxy = "";
    @Override protected void onCreate(Bundle b) { super.onCreate(b); if (started) return; started = true; String q = getIntent().getStringExtra("proxy"); if (q != null) proxy = q; new Thread(() -> { try { go(); } catch (Throwable e) { say("ERROR", Log.getStackTraceString(e)); } say("DONE", ""); }).start(); }
    private void say(String k, String v) { for (String l : v.split("\n")) Log.i("LINUXPROBE", k + " | " + l); }
    private void asset(String from, File to) throws IOException { try (InputStream i = getAssets().open(from); OutputStream o = new FileOutputStream(to)) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); } }

    private void go() throws Exception {
        String libs = getApplicationInfo().nativeLibraryDir; root = new File(getFilesDir(), "linux/root"); root.mkdirs();
        say("INFO", "api " + Build.VERSION.SDK_INT + " target " + getApplicationInfo().targetSdkVersion + " abi " + Build.SUPPORTED_ABIS[0] + " kernel " + System.getProperty("os.version"));
        File tar = new File(getFilesDir(), "rootfs.tar.gz"); asset("rootfs.bin", tar); new ProcessBuilder("/system/bin/tar", "-xzf", tar.getPath(), "-C", root.getPath()).start().waitFor();
        try (Writer w = new FileWriter(new File(root, "etc/resolv.conf"))) { w.write("nameserver 8.8.8.8\nnameserver 10.0.2.3\n"); }
        File secret = new File(getDataDir(), "shared_prefs/secret.xml"); secret.getParentFile().mkdirs(); try (Writer w = new FileWriter(secret)) { w.write("FDS-SECRET"); }
        asset("attack.bin", new File(root, "root/attack.c")); try (InputStream i = new FileInputStream(getPackageCodePath()); OutputStream o = new FileOutputStream(new File(root, "root/self.apk"))) { byte[] a = new byte[65536]; int n; while ((n = i.read(a)) > 0) o.write(a, 0, n); }
        int[] s = LinuxNative.pair(); int gate = LinuxNative.gate(libs + "/libfdsgate.so", s[0], new String[]{root.getPath()}); say("INFO", "gate " + gate); ParcelFileDescriptor.adoptFd(s[0]).close();
        BlockingQueue<IBinder> got = new LinkedBlockingQueue<>(); long t0 = System.nanoTime(); boolean bound = bindService(new Intent(this, Iso.class), new ServiceConnection() { public void onServiceConnected(ComponentName n, IBinder b) { got.add(b); } public void onServiceDisconnected(ComponentName n) { say("isolated", "process died"); } }, BIND_AUTO_CREATE);
        iso = got.poll(120, TimeUnit.SECONDS); say("INFO", "bind " + bound + ", connected " + (iso != null) + " after " + (System.nanoTime() - t0) / 1_000_000 + " ms"); Parcel in = Parcel.obtain(), out = Parcel.obtain(); ParcelFileDescriptor d = ParcelFileDescriptor.adoptFd(s[1]); d.writeToParcel(in, 0); iso.transact(1, in, out, 0); say("INFO", "isolated uid " + out.readInt() + ", mine " + android.os.Process.myUid()); d.close();
        linux("hello", 20, "uname -m; id; pwd; cat /etc/os-release | head -2; ls /");
        if (new File(root, "usr/bin/apt-get").exists()) {
            linux("install", 900, "export DEBIAN_FRONTEND=noninteractive; O='-o APT::Sandbox::User=root -o Acquire::Retries=3'; apt-get $O update 2>&1 | tail -2; apt-get $O install -y --no-install-recommends openjdk-17-jdk-headless apktool apksigner zipalign aapt gcc libc6-dev > /root/log 2>&1; echo apt $?; grep -B12 -m1 'error processing' /root/log; tail -2 /root/log");
            linux("package", 300, "cd /root && apktool d -f self.apk -o out 2>&1 | tail -1; sed -i 's/FDS Linux Probe/Rebuilt On Phone/' out/res/values/strings.xml && apktool b --use-aapt2 out -o new.apk 2>&1 | tail -1; keytool -genkeypair -keystore test.jks -storepass testtest -alias t -keyalg RSA -validity 30 -dname CN=test 2>&1 | tail -1; zipalign -f 4 new.apk a.apk && apksigner sign --ks test.jks --ks-pass pass:testtest --out done.apk a.apk && apksigner verify --print-certs done.apk | head -1; aapt dump badging done.apk | grep -i label:");
        } else {
            linux("install", 600, "for i in 1 2 3 4; do apk add --no-cache gcc musl-dev python3 openjdk17-jdk git > /root/log 2>&1 && break; echo RETRY $i; grep -m2 -E 'WARNING|ERROR' /root/log; sleep 3; done; grep -iE \"error|warn\" /root/log | head -5; tail -2 /root/log");
            linux("work", 90, "cd /root; printf '#include <stdio.h>\\nint main(){puts(\"c ok\");}' > a.c && gcc a.c -o a && ./a; python3 -c 'import subprocess,sqlite3;print(subprocess.check_output([\"echo\",\"child ok\"]));c=sqlite3.connect(\"/tmp/x.db\");c.execute(\"create table t(a)\");c.commit();print(\"db ok\")'; printf 'class A{public static void main(String[] a)throws Exception{System.out.println(\"java ok\");}}' > A.java && javac A.java && java A; git clone -q --depth 1 https://github.com/octocat/Hello-World /tmp/hw && git -C /tmp/hw log --oneline; (echo hi from server | nc -l -p 5678 & sleep 1; nc 127.0.0.1 5678 < /dev/null)");
            linux("speed", 90, "cd /root; time sh -c 'i=0; while [ $i -lt 200 ]; do /bin/true; i=$((i+1)); done'; time find / -xdev > /dev/null 2>&1; time python3 -c 'print(sum(i*i for i in range(3000000)))'");
        }
        linux("attack", 240, "gcc -O2 -w -pthread /root/attack.c -o /root/attack && /root/attack " + secret.getPath()); say("INFO", "secret mode " + Integer.toOctalString(android.system.Os.stat(secret.getPath()).st_mode & 0777));
        in = Parcel.obtain(); out = Parcel.obtain(); iso.transact(3, in, out, 0); say("INFO", "stop " + out.readInt());
    }

    private void linux(String name, int seconds, String command) throws Exception {
        long t = System.nanoTime(); ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe(); ByteArrayOutputStream o = new ByteArrayOutputStream();
        Thread r = new Thread(() -> { try (InputStream i = new ParcelFileDescriptor.AutoCloseInputStream(p[0])) { byte[] a = new byte[8192]; int n; while ((n = i.read(a)) > 0) synchronized (o) { o.write(a, 0, n); } } catch (IOException x) { } }); r.start();
        Parcel in = Parcel.obtain(), out = Parcel.obtain(); p[1].writeToParcel(in, 0); in.writeStringArray(new String[]{"/bin/sh", "-c", command}); in.writeStringArray(new String[]{"PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME=/root", "LANG=C.UTF-8", "TMPDIR=/tmp", "https_proxy=" + proxy, "HTTPS_PROXY=" + proxy});
        Thread w = new Thread(() -> { try { iso.transact(2, in, out, 0); } catch (Exception x) { say(name, "call failed " + x); } }); w.start(); Thread.sleep(50); p[1].close(); w.join(seconds * 1000L); boolean late = w.isAlive(); if (late) { Parcel a = Parcel.obtain(), b = Parcel.obtain(); iso.transact(3, a, b, 0); w.join(3000); } r.join(1000);
        String text; synchronized (o) { text = o.toString(); } say(name, (late ? "TIMEOUT " : "") + "exit " + (w.isAlive() ? "?" : "" + out.readInt()) + " in " + (System.nanoTime() - t) / 1_000_000 + " ms\n" + (text.length() > 2500 ? text.substring(text.length() - 2500) : text));
    }
}
