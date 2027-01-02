package app.fds.linuxprobe;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

/** 同一个应用里的隔离进程：系统给它另一个身份，没有任何权限。 */
public class Iso extends Service {
    static native String test(int dir, int file, int write, int socket, int app, String libs, String secret);
    @Override public IBinder onBind(Intent i) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
                String r;
                try {
                    System.loadLibrary("iso"); ParcelFileDescriptor[] f = new ParcelFileDescriptor[4];
                    for (int k = 0; k < 4; k++) f[k] = in.readInt() == 1 ? ParcelFileDescriptor.CREATOR.createFromParcel(in) : null;
                    r = test(f[0] == null ? -1 : f[0].getFd(), f[1].getFd(), f[2].getFd(), f[3] == null ? -1 : f[3].getFd(), in.readInt(), in.readString(), in.readString());
                } catch (Throwable e) { r = "ERROR " + e; }
                out.writeString(r); return true;
            }
        };
    }
}
