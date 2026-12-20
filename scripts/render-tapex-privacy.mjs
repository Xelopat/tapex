// Run from the repository root. The in-app offline copies are the source.
import { readFileSync, writeFileSync } from 'node:fs'

function section(lang, title) {
    const body = readFileSync('app/src/main/assets/privacy-' + lang + '.txt', 'utf8')
        .trim().replace(/\r/g, '').replaceAll('&', '&amp;').replaceAll('<', '&lt;')
        .replace(/\((https:\/\/[^)\s]+)\)/g, '(<a href="$1">$1</a>)')
        .replace(/[\w.+-]+@[\w.-]+\.[a-z]+/gi, '<a href="mailto:$&">$&</a>')
        .split('\n\n').map(block => {
            if (block.startsWith('• ')) return '<ul><li>' + block.slice(2).split('\n• ').join('</li><li>') + '</li></ul>'
            if (block === 'Отправка отзывов и отчётов о сбоях') return '<h2 id="feedback">' + block + '</h2>'
            if (block === 'Feedback and crash reports') return '<h2 id="feedback-en">' + block + '</h2>'
            return block.length < 50 ? '<h2>' + block + '</h2>' : '<p>' + block + '</p>'
        })
    return ['<article id="' + lang + '" lang="' + lang + '">', '<h1>' + title + '</h1>', ...body, '</article>'].join('\n')
}

writeFileSync('site/tapex/privacy.html', [
    '<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">',
    '<link rel="canonical" href="https://tapex-reader.ru/privacy.html">',
    '<link rel="icon" type="image/png" href="./icon.png">',
    '<title>Tapex Reader · Политика конфиденциальности · Privacy policy</title>',
    '<style>body{background:#fcf7e9;color:#303550;font:17px/1.65 system-ui;margin:auto;padding:5vw;max-width:740px;overflow-wrap:anywhere}nav{display:flex;flex-wrap:wrap;gap:1em}b{margin-right:auto}a{color:#40548a}h1,h2{font-family:Georgia,serif;font-weight:400;line-height:1.2}h1{font-size:clamp(28px,6vw,44px)}h2{margin-top:1.6em}article{border-top:1px solid #d5d3c9;margin-top:2em}li{margin:1em 0}</style>',
    '<nav><b><a href="./">Tapex Reader</a></b><a href="#ru">Русский</a><a href="#en" lang="en">English</a></nav>',
    section('ru', 'Политика конфиденциальности'), section('en', 'Privacy policy'), '</html>', ''
].join('\n'))
