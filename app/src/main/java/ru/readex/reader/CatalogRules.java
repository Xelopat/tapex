package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

final class CatalogRules {
    static final String DEFAULT_EXTENSIONS = "pdf txt md html htm xhtml doc docx odt rtf chm rar";
    static final String DEFAULT_FOLDERS = "";

    final String extensions;
    final String folders;
    private final Set<String> blockedExtensions = new LinkedHashSet<>();
    private final Set<String> blockedFolders = new LinkedHashSet<>();

    CatalogRules(String extensions, String folders) {
        this.extensions = extensions.trim();
        this.folders = folders.trim();
        blockedExtensions.addAll(extensionTokens(this.extensions));
        for (String item : this.folders.split("\\R")) {
            String path = folderKey(item);
            if (!path.isEmpty()) blockedFolders.add(path);
        }
    }

    static LinkedHashSet<String> extensionTokens(String value) {
        LinkedHashSet<String> tokens=new LinkedHashSet<>();
        for(String item:value.split("[\\s,;]+")){
            String ext=normalize(item).replaceFirst("^\\.+", "");
            if(!ext.isEmpty())tokens.add(ext);
        }
        return tokens;
    }

    static CatalogRules load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("catalog-rules", Context.MODE_PRIVATE);
        return new CatalogRules(prefs.getString("extensions", DEFAULT_EXTENSIONS),
                                prefs.getString("folders", DEFAULT_FOLDERS));
    }

    void save(Context context) {
        context.getSharedPreferences("catalog-rules", Context.MODE_PRIVATE).edit()
            .putString("extensions", extensions).putString("folders", folders).apply();
    }

    boolean sameExclusions(CatalogRules other) {
        return blockedExtensions.equals(other.blockedExtensions)&&blockedFolders.equals(other.blockedFolders);
    }

    boolean allowsExtension(String filename) {
        String ext = Book.extension(filename);
        if (!Book.FORMATS.contains(ext) || blockedExtensions.contains(ext)) return false;
        String lower = normalize(filename);
        int dot = lower.indexOf('.');
        while (dot >= 0) {
            if (blockedExtensions.contains(lower.substring(dot + 1))) return false;
            dot = lower.indexOf('.', dot + 1);
        }
        return true;
    }

    boolean allows(Book book) {
        return allowsExtension(book.name) && !blocksFolder(parentPath(book));
    }

    boolean visibleInLibrary(Context context,Book book) {
        // Scan exclusions must not hide an explicit cloud, ZIP or catalog import.
        return allows(book)||BookImport.isCatalogCopy(context,book)||LibraryTransfer.isStored(context,book);
    }

    boolean blocksFolder(String absolutePath) {
        String directory = folderKey(absolutePath);
        String withBoundaries = "/" + directory + "/";
        for (String rule : blockedFolders) {
            if (rule.startsWith("/")) {
                if (directory.equals(rule) || directory.startsWith(rule + "/")) return true;
            } else if (withBoundaries.contains("/" + rule + "/")) return true;
        }
        return false;
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).trim().toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    static String folderKey(String value) {
        return normalize(value).replace('\\', '/').replaceAll("/+", "/").replaceFirst("/+$", "");
    }

    private static String parentPath(Book book) {
        String location = book.identity;
        if(!location.startsWith("/"))return "";
        int slash = location.lastIndexOf('/');
        return slash < 0 ? "" : location.substring(0, slash);
    }
}
