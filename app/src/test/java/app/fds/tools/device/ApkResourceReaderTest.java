package app.fds.tools.device;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;

public final class ApkResourceReaderTest {
    static File apk;
    static int checks;
    static void check(boolean yes) {
        if (!yes) throw new AssertionError("case " + checks);
        checks++;
    }
    static void add(ZipOutputStream zip, String path, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
    static String read(String q, String name, int at, int n) throws IOException {
        String page = ApkResourceReader.read(apk, q, name, at, n);
        check(page.length() <= 4000);
        return page;
    }
    static void reject(String q, String name, int at, int n) throws IOException {
        try {
            read(q, name, at, n);
            throw new AssertionError("accepted " + name);
        } catch (IllegalArgumentException | IOException expected) { checks++; }
    }
    static String repeat(String value, int n) {
        StringBuilder s = new StringBuilder();
        while (n-- > 0) s.append(value);
        return s.toString();
    }
    static int cursor(String page) {
        String value = page.substring(page.lastIndexOf(':') + 1, page.length() - 1);
        return value.equals("null") ? -1 : Integer.parseInt(value);
    }
    @Test public void readOnlyArchiveBoundaries() throws Exception {
        apk = File.createTempFile("mock-app", ".apk");
        String[] unsafe = {"/assets/a.txt","res/rawX/a.txt","classes.dex","res/xml/a.xml","res/raw-/a.txt",
                "assets/../a.txt","assets/./a.txt","assets//a.txt","assets/..\\a.txt","assets/f\na.json"};
        String longValue = repeat("a",3950) + repeat("🦊",3000) + "终";
        try {
            try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(apk))) {
                for (String name : unsafe) add(z,name,"private");
                add(z,"assets/",""); add(z,"assets/战役[A].JSON","中");
                add(z,"res/raw/战役.csv","x"); add(z,"res/raw-b+zh+Hans/other.txt","a\n\r\t\"\\");
                add(z,"assets/nul.txt",repeat("a",4096)+"\0");
                add(z,"assets/bin.txt","a\1"); add(z,"assets/bin.bin","text");
                add(z,"assets/big.json",repeat("a",524289)); add(z,"assets/empty.ini","");
                add(z,"assets/line.txt",longValue);
                z.putNextEntry(new ZipEntry("assets/bad.txt")); z.write(0xff); z.closeEntry();
                for(int i=0;i<80;i++) add(z,"assets/name"+i+repeat("测",130)+".xml","");
            }
            String first = read("战役","",0,1);
            check(first.equals("{\"entries\":[{\"path\":\"assets/战役[A].JSON\",\"size\":3}],\"next_offset\":1}"));
            check(read("战役","",1,1).equals("{\"entries\":[{\"path\":\"res/raw/战役.csv\",\"size\":1}],\"next_offset\":null}"));
            check(read("战役[a]","",0,60).contains("战役[A]"));
            check(read("","res/raw-b+zh+Hans/other.txt",0,0).equals("{\"text\":\"a\\n\\r\\t\\\"\\\\\",\"next_offset\":null}"));
            check(read("","assets/empty.ini",0,90).equals("{\"text\":\"\",\"next_offset\":null}"));
            check(read("","assets/战役[A].JSON",1,1).equals("{\"text\":\"\",\"next_offset\":null}"));
            int off = 0;
            StringBuilder sb = new StringBuilder();
            do {
                String s = read("","assets/line.txt",off,-1);
                String piece = s.substring(9,s.lastIndexOf("\",\"next_offset\":"));
                check(!Character.isLowSurrogate(piece.charAt(0)) && !Character.isHighSurrogate(piece.charAt(piece.length()-1)));
                sb.append(piece); off = cursor(s);
                check(off == -1 || off == sb.codePointCount(0,sb.length()));
            } while (off >= 0);
            check(sb.toString().equals(longValue));
            int seen = 0;
            do {
                String s = read("","",seen,60);
                int n = s.split("\"path\":",-1).length-1;
                check(n>0 && n<=60); seen+=n;
                if(cursor(s)==-1) break;
                check(cursor(s)==seen);
            } while(true);
            check(seen==90);
            for(String name : unsafe) reject("",name,0,1);
            for(String tail : new String[]{"nul.txt","bin.txt","bin.bin","big.json","bad.txt","absent.txt"})
                reject("","assets/"+tail,0,1);
            reject("x","assets/line.txt",0,1); reject("","assets/line.txt",7000,1);
            reject("","",0,0); reject("","",0,61); reject("","",-1,1); reject("战役","",3,1);
            check(checks >= 50);
        } finally { apk.delete(); }
    }
}
