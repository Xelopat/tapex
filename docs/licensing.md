# Лицензия и исходники выпуска

Код «Tapex» доступен по GPL версии 3 или более поздней. Полный текст находится в [LICENSE](../LICENSE). Сторонние компоненты сохраняют свои лицензии. В приложении их тексты доступны через «Настройки библиотеки» → «О приложении» → «Лицензии».

## Что публиковать вместе с APK

1. Создать тег для коммита, из которого собран APK. Исходники и инструкции должны соответствовать именно бинарному выпуску.
2. Собрать архив соответствующего исходного кода. Включить исходники приложения, сценарии сборки и код поставляемых библиотек в форме, пригодной для изменений. Для минифицированных ZIP/zlib и скомпилированной стандартной библиотеки Kotlin сохранить соответствующие исходники, указанные ниже. Если версия зависимости меняется при сборке, взять исходники этой версии.
3. Разместить ссылку на архив исходников рядом со ссылкой на APK на сайте и в описании выпуска. Сохранить тексты лицензий и уведомления об авторстве.

## Сторонние компоненты

| Компонент | Лицензия и исходники |
| --- | --- |
| DjVu.js | GPL-2.0-or-later. Адаптированный код декодера в `app/src/main/assets/vendor/djvu`. |
| CHMLib | LGPL-2.1-or-later, включая LZX под GPL-2.0-or-later с исключением для распространения в составе CHMLib. Код и JNI в `app/src/main/cpp`. |
| foliate-js | MIT. Код в `app/src/main/assets/vendor/fol`. |
| zip.js | BSD-3-Clause. [Исходники 2.8.22](https://github.com/gildas-lormeau/zip.js/tree/v2.8.22). |
| fflate | MIT. [Исходники 0.8.2](https://github.com/101arrowz/fflate/tree/v0.8.2). |
| bitjs | MIT. Код в `app/src/main/assets/vendor/bitjs`. |
| SheetJS CFB | Apache-2.0. Код в `app/src/main/assets/vendor/cfb`, [пакет версии 1.2.2](https://www.npmjs.com/package/cfb/v/1.2.2). |
| S Pen Remote Open SDK | Apache-2.0. Код в `third_party/spen-remote-open`. |
| Kotlin standard library | Apache-2.0. [Исходники 2.2.10](https://github.com/JetBrains/kotlin/tree/v2.2.10/libraries/stdlib) для проверенной Windows-сборки из Android Studio. Версия определяется используемым компилятором. |
| Сетевой клиент | OkHttp 5.1.0, Okio 3.15.0 и AndroidX. См. уведомления в `app/src/main/assets/licenses/Cloud-NOTICE.txt`. |
| PDF.js | [6.5.438](https://github.com/mozilla/pdf.js/tree/v6.5.438), Apache-2.0. В приложении доступны NOTICE и LICENSE из vendor/pdfjs. |
| Google Play services | Уведомления зависимостей из third_party_licenses в AAR собраны в Google-Third-Party.txt. play-services-auth 21.6.0 и его зависимости. [Условия SDK](https://developer.android.com/studio/terms.html). Перед публичным выпуском проверить совместимость условий распространения с лицензией проекта. |
| Шрифты каталога | SIL Open Font License. Ссылки на файлы и ревизии в `app/src/main/assets/font-catalog.json`, уведомления в `app/src/main/assets/font-licenses.txt`. |

## Проверка перед распространением

Для проверки содержимого APK сверяй список в `ThirdPartyLicenses.java` с путями внутри собранного архива. Отдельно проверь файлы в `assets/fonts/licenses` и `assets/font-licenses.txt`. Сопоставь версии с деревом зависимостей реально распространяемого варианта. Для Debug эта команда выводит дерево без сборки выпуска.

```powershell
gradle :app:dependencies --configuration debugRuntimeClasspath
```

Архив Git фиксирует состояние репозитория. До распространения бинарного выпуска сверь полноту комплекта по [разделам 1 и 6 GPLv3](https://www.gnu.org/licenses/gpl-3.0.html#section6), в том числе исходные формы сжатых сторонних компонентов. Для Google Play services отдельно проверь [условия SDK из POM play-services-auth 21.6.0](https://developer.android.com/studio/terms.html) и права на распространение вместе с кодом проекта. Наличие текстов лицензий само по себе этого вопроса не решает.
