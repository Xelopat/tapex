// Run from the repository root. The in-app offline copies are the source.
import { readFileSync, writeFileSync } from 'node:fs'

function removal(lang) {
    const ru = lang === 'ru'
    const title = ru ? 'Как удалить данные Tapex Reader' : 'How to delete your Tapex Reader data'
    const contact = '<a href="mailto:xelopat@gmail.com?subject=Tapex%20Reader%20%E2%80%94%20' + (ru ? 'Удаление' : 'Deletion') + '">xelopat@gmail.com</a>'
    const steps = ru ? [
        'Напиши на ' + contact + ' с темой «Tapex Reader — удаление».',
        'Укажи, что удалить — оценку, текст отзыва или отчёт о сбое. Добавь примерную дату, время, часовой пояс и откуда отправил обращение (сайт или приложение). Пароль, книги и данные аккаунта Google не нужны.',
        'Отправь письмо. У обращений нет привязки к профилю. Если данных недостаточно для поиска записи, мы уточним детали по почте.'
    ] : [
        'Email ' + contact + ' with the subject “Tapex Reader — Deletion”.',
        'Tell us whether to remove a rating, feedback or a crash report. Include the approximate date, time, time zone and whether you used the app or the website. Do not send passwords, books or Google Account details.',
        'Send the request. Reports are not linked to profiles. If we cannot identify the record, we will ask for more details by email.'
    ]
    const scope = ru ? [
        'Мы удалим найденное обращение вместе с оценкой, комментарием и приложенными сведениями о сбое. Без запроса срок хранения составляет до 90 дней или до 30 дней для старых форм. Переписка по запросу хранится на время его обработки и выполнения требований закона.',
        'В Tapex нет собственной учётной записи. Разработчик не может удалить файлы на твоём устройстве или в твоём Google Диске. Для удаления локальной базы очисти хранилище Tapex в настройках Android. Книги в общих папках, архивы ZIP и копии на Диске удали отдельно. Отключение синхронизации не удаляет облачные копии.'
    ] : [
        'We will delete the identified submission, including the rating, comment and attached crash details. Without a request, submissions are kept for up to 90 days, or up to 30 days for older forms. We keep correspondence while handling the request and meeting legal obligations.',
        'There is no Tapex account. The developer cannot delete files on your device or in your Google Drive. To erase the local database, clear Tapex storage in Android settings. Remove books in shared folders, ZIP archives and Drive copies separately. Turning off sync does not delete cloud copies.'
    ]
    return '<section id="delete-' + lang + '"><h2>' + title + '</h2><ol>' +
        steps.map(step => '<li>' + step + '</li>').join('') + '</ol>' +
        scope.map(item => '<p>' + item + '</p>').join('') + '</section>'
}

function section(lang, title) {
    const body = readFileSync('app/src/main/assets/privacy-' + lang + '.txt', 'utf8')
        .replace('через сайт (https://tapex-reader.ru/)', 'по адресу xelopat@gmail.com')
        .replace('via the website (https://tapex-reader.ru/)', 'at xelopat@gmail.com')
        .trim().replace(/\r/g, '').replaceAll('&', '&amp;').replaceAll('<', '&lt;')
        .replace(/\((https:\/\/[^)\s]+)\)/g, '(<a href="$1">$1</a>)')
        .replace(/[\w.+-]+@[\w.-]+\.[a-z]+/gi, '<a href="mailto:$&">$&</a>')
        .split('\n\n').map(block => {
            if (block.startsWith('• ')) return '<ul><li>' + block.slice(2).split('\n• ').join('</li><li>') + '</li></ul>'
            if (block === 'Отправка отзывов и отчётов о сбоях') return '<h2 id="feedback">' + block + '</h2>'
            if (block === 'Feedback and crash reports') return '<h2 id="feedback-en">' + block + '</h2>'
            return block.length < 50 ? '<h2>' + block + '</h2>' : '<p>' + block + '</p>'
        })
    return ['<article id="' + lang + '" lang="' + lang + '">', '<h1>' + title + '</h1>', '<a href="#delete">' + (lang === 'ru' ? 'Запросить удаление данных' : 'Request data deletion') + '</a>', ...body, removal(lang), '</article>'].join('\n')
}

writeFileSync('site/tapex/privacy.html', [
    '<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">',
    '<link rel="canonical" href="https://tapex-reader.ru/privacy.html">',
    '<link rel="icon" type="image/png" href="./icon.png">',
    '<title>Tapex Reader · Политика конфиденциальности · Privacy policy</title>',
    '<style>body{background:#fcf7e9;color:#303550;font:17px/1.65 system-ui;margin:auto;padding:5vw;max-width:740px;overflow-wrap:anywhere}nav{display:flex;flex-wrap:wrap;gap:1em}b{margin-right:auto}a{color:#40548a}h1,h2{font-family:Georgia,serif;font-weight:400;line-height:1.2}h1{font-size:clamp(28px,6vw,44px)}h2{margin-top:1.6em}article{border-top:1px solid #d5d3c9;margin-top:2em}li{margin:1em 0}</style>',
    '<nav><b><a href="./">Tapex Reader</a></b><a href="#ru">Русский</a><a href="#en" lang="en">English</a></nav>',
    section('ru', 'Политика конфиденциальности'), section('en', 'Privacy policy'),
    `<script>
    function selectPolicy() {
        let saved;
        try { saved = localStorage.getItem('tapex-language') } catch {}
        const lang = ['#en','#feedback-en'].includes(location.hash) ? 'en'
            : ['#ru','#feedback'].includes(location.hash) ? 'ru'
            : saved === 'en' || saved === 'ru' ? saved : /^ru(?:-|$)/i.test(navigator.language) ? 'ru' : 'en';
        document.documentElement.lang = lang;
        document.title = lang === 'en' ? 'Tapex Reader — Privacy policy' : 'Tapex Reader — Политика конфиденциальности';
        document.getElementById('en').hidden = lang !== 'en';
        document.getElementById('ru').hidden = lang !== 'ru';
        document.querySelector('nav b a').href = './?lang=' + lang;
        const anchor = location.hash === '#delete' ? 'delete-' + lang : location.hash.slice(1);
        if (anchor) document.getElementById(anchor)?.scrollIntoView();
    }
    selectPolicy();
    window.addEventListener('hashchange', selectPolicy);
    </script></html>`, ''
].join('\n'))
