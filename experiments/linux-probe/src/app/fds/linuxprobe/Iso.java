package app.fds.linuxprobe;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import app.fds.linux.LinuxNative;

/** 同一个应用里的隔离进程：系统给它另一个身份，没有任何权限。环境里的程序都在这里面跑。 */
public class Iso extends Service {
    private ParcelFileDescriptor door;
    @Override public IBinder onBind(Intent i) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
                try {
                    if (code == 1) { door = ParcelFileDescriptor.CREATOR.createFromParcel(in); out.writeInt(android.os.Process.myUid()); }
                    if (code == 2) { ParcelFileDescriptor o = ParcelFileDescriptor.CREATOR.createFromParcel(in); ParcelFileDescriptor n = ParcelFileDescriptor.open(new java.io.File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY);
                        int p = LinuxNative.spawn(getApplicationInfo().nativeLibraryDir + "/libfdsbox.so", door.getFd(), "/root", in.createStringArray(), in.createStringArray(), n.getFd(), o.getFd(), o.getFd()); o.close(); n.close(); out.writeInt(p < 0 ? p : LinuxNative.await(p)); }
                    if (code == 3) out.writeInt(LinuxNative.signal(-1, 9));
                } catch (Throwable e) { out.writeInt(-9999); out.writeString(String.valueOf(e)); }
                return true;
            }
        };
    }
}
