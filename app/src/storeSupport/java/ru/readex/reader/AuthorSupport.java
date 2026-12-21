package ru.readex.reader;

final class AuthorSupport {
    static final boolean OPENS_SITE=true;
    private AuthorSupport(){}

    static void open(LibraryActivity host,LibraryActivity.LibrarySettings menu){
        menu.openExternalPage("https://tapex-reader.ru/#support");
    }
}
