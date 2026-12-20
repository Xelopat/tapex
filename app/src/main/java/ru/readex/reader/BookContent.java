package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class BookContent {
    static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    private static final String HEX = "0123456789abcdef";

    static InputStream open(Context context, Book book, String entry) throws IOException {
        if (entry.isEmpty()) return BookMetadata.open(context, book);
        ZipInputStream input = new ZipInputStream(BookMetadata.open(context, book));
        try {
            for (ZipEntry member; (member = input.getNextEntry()) != null;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (!member.isDirectory() && entry.equals(member.getName())) return input;
            }
            throw new FileNotFoundException(entry);
        } catch (IOException | RuntimeException failure) {
            input.close();
            throw failure;
        }
    }

    static String hash(Context context, Book book, String entry) throws IOException {
        try (InputStream input = open(context, book, entry)) {
            return read(input, null, MAX_BYTES).hash;
        }
    }

    static String hashForOpening(Context context,Book book,String entry) throws IOException {
        if(book.isDocument()||Build.VERSION.SDK_INT<27)return hash(context,book,entry);
        String initial=fileStamp(book.location);
        if(initial==null)return hash(context,book,entry);
        SharedPreferences cached=context.getSharedPreferences("reader-content-hashes",Context.MODE_PRIVATE);
        String key=book.readerId()+":"+entry;
        String prefix=initial+":";
        String value=cached.getString(key,"");
        if(value.startsWith(prefix)&&value.length()==prefix.length()+64)return value.substring(prefix.length());
        String digest=hash(context,book,entry);
        if(initial.equals(fileStamp(book.location)))cached.edit().putString(key,prefix+digest).apply();
        return digest;
    }

    static String fileStamp(String path){
        try{
            StructStat file=Os.stat(path);
            String identity=file.st_dev+":"+file.st_ino+":"+file.st_size+":";
            if(Build.VERSION.SDK_INT<27){
                // Oreo 8.0 has only second-resolution stat fields. Keep the inode
                // and check the filesystem mtime too. Never cache hashes on API 26.
                java.nio.file.attribute.FileTime modified=java.nio.file.Files.getLastModifiedTime(
                    java.nio.file.Paths.get(path),java.nio.file.LinkOption.NOFOLLOW_LINKS);
                return identity+file.st_mtime+":"+file.st_ctime+":"+modified;
            }
            return identity+file.st_mtim.tv_sec+":"+file.st_mtim.tv_nsec+":"+
                file.st_ctim.tv_sec+":"+file.st_ctim.tv_nsec;
        }catch(ErrnoException|IOException|SecurityException unavailable){return null;}
    }

    static Fingerprint read(InputStream input, OutputStream output, long limit) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        byte[] buffer = new byte[64 * 1024];
        long length = 0;
        for (int count; (count = input.read(buffer)) != -1;) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            length += count;
            if (length > limit) throw new IOException("File exceeds transfer limit");
            digest.update(buffer, 0, count);
            if (output != null) output.write(buffer, 0, count);
        }
        return new Fingerprint(hex(digest.digest()), length);
    }

    static String hex(byte[] bytes) {
        StringBuilder hash = new StringBuilder(bytes.length*2);
        for (byte value : bytes) {
            hash.append(HEX.charAt((value & 0xff) >>> 4)).append(HEX.charAt(value & 15));
        }
        return hash.toString();
    }

    static final class Fingerprint {
        final String hash;
        final long length;

        Fingerprint(String hash, long length) {
            this.hash = hash;
            this.length = length;
        }
    }
}
