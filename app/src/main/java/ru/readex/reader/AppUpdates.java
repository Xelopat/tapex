package ru.readex.reader;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import android.content.SharedPreferences;
import android.net.Uri;
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;
import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

final class AppUpdates {
    private static final String SITE = "https://tapex-reader.ru/";
    private static final int MAX_RELEASE_BYTES = 4096;
    private static final int TIMEOUT_MS = 6000;
    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private static final String NEXT_CHECK = "next-check";
    private static final String LATEST_RELEASE = "latest-release";
    static final String LATEST_CODE = "latest-code";
    private static CompletableFuture<Release> pendingCheck;

    private AppUpdates() {}

    private static volatile Boolean compatibleSigner;

    static boolean websiteChannel(boolean debug,String signer) {
        // Store builds never opt in, even after a restore with no known installer.
        return !debug && !signer.isEmpty();
    }

    static boolean supportsWebsiteUpdates(Context context) {
        if(!websiteChannel(BuildConfig.DEBUG,BuildConfig.WEBSITE_SIGNER))return false;
        PackageManager manager=context.getPackageManager();
        String name=context.getPackageName();
        String installer=manager.getInstallerPackageName(name);
        if ("com.android.vending".equals(installer)||"ru.vk.store".equals(installer)) return false;
        if (compatibleSigner!=null) return compatibleSigner;
        try {
            Signature[] signatures=Build.VERSION.SDK_INT>=28
                ?manager.getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES).signingInfo.getApkContentsSigners()
                :manager.getPackageInfo(name,PackageManager.GET_SIGNATURES).signatures;
            if(signatures==null||signatures.length!=1)return false;
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray());
            compatibleSigner=BuildConfig.WEBSITE_SIGNER.equals(BookContent.hex(digest));
            return compatibleSigner;
        } catch(PackageManager.NameNotFoundException|NoSuchAlgorithmException unavailable) {
            return false;
        }
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("app-updates", Context.MODE_PRIVATE);
    }

    static synchronized void checkWhenDue(Context context) {
        if (!supportsWebsiteUpdates(context)) return;
        SharedPreferences state = preferences(context);
        long now = System.currentTimeMillis();
        long due = state.getLong(NEXT_CHECK, 0);
        if (due == 0 || due > now + DAY) {
            state.edit().putLong(NEXT_CHECK, now + ThreadLocalRandom.current().nextLong(1, DAY)).apply();
        } else if (due <= now) {
            check(context);
        }
    }

    static synchronized CompletableFuture<Release> check(Context context) {
        if (pendingCheck != null && !pendingCheck.isDone()) return pendingCheck;
        SharedPreferences state = preferences(context);
        // A failed attempt also waits a day before retrying automatically.
        state.edit().putLong(NEXT_CHECK, System.currentTimeMillis() + DAY).apply();
        pendingCheck = CompletableFuture.supplyAsync(() -> {
            try {
                String body = latest();
                Release release = parseRelease(body);
                state.edit().putLong(LATEST_CODE, release.code).putString(LATEST_RELEASE, body).apply();
                return release;
            } catch (IOException | JSONException error) {
                throw new CompletionException(error);
            }
        });
        return pendingCheck;
    }

    static Release cached(Context context) {
        String body = preferences(context).getString(LATEST_RELEASE, null);
        if (body == null) return null;
        try { return parseRelease(body); }
        catch (JSONException ignored) { return null; }
    }

    private static String latest() throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(SITE + "release.json").openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        try {
            if (connection.getResponseCode() != HttpsURLConnection.HTTP_OK) {
                throw new IOException("Release metadata unavailable");
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (body.size() + count > MAX_RELEASE_BYTES) throw new IOException("Release metadata too large");
                    body.write(buffer, 0, count);
                }
                return body.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    static Release parseRelease(String body) throws JSONException {
        JSONObject json = new JSONObject(body);
        long code = json.getLong("versionCode");
        String version = json.getString("versionName");
        if (code <= 0 || version.length() > 32 || !version.matches("[0-9]+(?:\\.[0-9]+)+")) {
            throw new JSONException("Invalid release version");
        }
        return new Release(code, version, json.optJSONObject("notes"));
    }

    static final class Release {
        final long code;
        final String version;
        private final JSONObject notes;

        private Release(long code, String version, JSONObject notes) {
            this.code = code;
            this.version = version;
            this.notes = notes;
        }

        List<String> notes(String language) {
            List<String> lines = new ArrayList<>();
            if (notes == null) return lines;
            JSONArray items = notes.optJSONArray(language);
            if (items == null) items = notes.optJSONArray("en");
            if (items != null) for (int i = 0; i < items.length(); i++) {
                Object item = items.opt(i);
                if (item instanceof String && !((String) item).trim().isEmpty()) lines.add(((String) item).trim());
            }
            return lines;
        }

        Uri downloadUri() {
            return Uri.parse(SITE + "tapex-" + version + ".apk");
        }
    }
}
