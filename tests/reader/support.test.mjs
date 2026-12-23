import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'

const read = path => readFileSync(new URL('../../' + path, import.meta.url), 'utf8')
const page = read('site/tapex/index.html')
const library = read('app/src/main/java/ru/readex/reader/LibraryActivity.java')
const direct = read('app/src/directSupport/java/ru/readex/reader/AuthorSupport.java')
const store = read('app/src/storeSupport/java/ru/readex/reader/AuthorSupport.java')

test('Tapex support links use the same destinations on the site and in Android', () => {
    const destinations = [
        'https://pay.cloudtips.ru/p/83e11370',
        'https://app.lava.top/xelopat?tabId=donate'
    ]
    for (const url of destinations) {
        assert.ok(page.includes(`href="${url}" target="_blank" rel="noopener noreferrer"`))
        assert.ok(direct.includes(`openExternalPage("${url}")`))
    }
})

test('the displayed and copied Solana address is identical across platforms', () => {
    const address = 'E5bu6aFiQDbVSPHeATmMb3n17dTSFqs3pfNiyCt8YGsU'
    assert.equal(page.match(/<code id="solana-address">([^<]+)<\/code>/)?.[1], address)
    assert.ok(page.includes('navigator.clipboard.writeText(address.textContent)'))
    assert.ok(direct.includes(`String address="${address}"`))
    assert.ok(direct.includes('wallet.setText(address)'))
    assert.ok(direct.includes('ClipData.newPlainText("Solana",address)'))
})

test('store builds have one external support link and no payment destinations', () => {
    const gradle = read('app/build.gradle')
    assert.match(gradle, /sourceSets\.release \{\s*java\.srcDir supportSource\(!websiteSigner\.isEmpty\(\)\)/)
    assert.match(gradle, /sourceSets\.debug \{\s*java\.srcDir supportSource\(!storePreview\)/)
    assert.match(store, /OPENS_SITE=true/)
    assert.ok(store.includes('menu.openExternalPage("https://tapex-reader.ru/#support")'))
    assert.equal(page.match(/<section id="support"/g)?.length, 1)
    assert.match(library, /void openWebsite\(\)\{\s*openExternalPage\("https:\/\/tapex-reader\.ru\/"\)/)
    assert.ok(library.includes('if(!BuildConfig.SHOW_SUPPORT||!AuthorSupport.OPENS_SITE)settingsLink(form,R.string.tapex_website'))
    assert.match(library, /if\(BuildConfig.SHOW_SUPPORT\)\{\s*Button support=settingsLink/)
    assert.ok(gradle.includes("providers.gradleProperty('tapexRuStore').orElse('false')"))
    assert.ok(gradle.includes("'SHOW_SUPPORT', (ruStore || !websiteSigner.isEmpty()).toString()"))
    assert.match(direct, /OPENS_SITE=false/)
    assert.doesNotMatch(store + library, /pay\.cloudtips\.ru|app\.lava\.top|Solana|E5bu6aFi/i)
    for (const locale of ['values','values-ru']) {
        const labels = read('app/src/storeSupport/res/' + locale + '/support.xml')
        assert.match(labels, /Support the author|Поддержать автора/)
        assert.doesNotMatch(labels, /CloudTips|Lava\.top|Solana/i)
    }
})

test('the site and Android submit feedback under the displayed retention limit', () => {
    const feedback = read('app/src/main/java/ru/readex/reader/Feedback.java')
    assert.match(page, /retentionDays:90/)
    assert.ok(feedback.includes('.put("retentionDays",90)'))
    for (const [locale, phrase] of [['values', '90 days'], ['values-ru', '90 дней']]) {
        assert.ok(page.includes(phrase))
        const strings = read('app/src/main/res/' + locale + '/strings.xml')
        assert.ok(strings.match(/name="feedback_info">([^<]+)/)[1].includes(phrase))
        assert.ok(!strings.match(/name="app_whats_new">([^<]+)/)[1].includes('%'))
    }
})

test('CloudTips requires a positive server decision independent of language', () => {
    assert.match(page, /id="cloudtips" hidden href="https:\/\/pay\.cloudtips\.ru/)
    assert.doesNotMatch(page, /:lang\(en\) \.(ru-only|ways)/)
    assert.ok(page.includes("fetch('https://xelopat.ru/tapex-methods'"))
    assert.ok(page.includes('if (methods?.cloudTips !== true) return;'))
    assert.match(page, /<a href="https:\/\/app\.lava\.top/)
    assert.match(page, /id="solana"/)
    const topics = [...page.matchAll(/<summary([^>]*)>/g)]
    assert.ok(topics.length >= 16)
    assert.ok(topics.every(m => m[1].includes('data-en="')))
})

test('language switch drops stale support anchor and guide starts with bilingual phone transfer', () => {
    assert.ok(page.includes("languageLink.href = '?lang=' + otherLanguage;"))
    assert.ok(page.indexOf('<section id="support"') < page.indexOf('<section id="guide"'))
    assert.match(page, /<details id="continue-reading" open>\s*<summary data-en="How can I continue reading on another phone\?"/)
    for (const step of ['settings', 'transfer', 'sync']) {
        for (const locale of ['ru', 'en']) {
            const file = 'guide-' + step + '-' + locale + '.webp'
            assert.ok(page.includes(file))
            assert.equal(read('site/tapex/' + file).slice(0, 4), 'RIFF')
        }
    }
})

test('rating and message are alternatives, crash details still need separate consent', () => {
    const feedback = read('app/src/main/java/ru/readex/reader/Feedback.java')
    assert.deepEqual([...page.matchAll(/name="rating" value="(\d)"/g)].map(m => m[1]), ['1','2','3','4','5'])
    assert.ok(page.includes('if ((!rating && !message) || send.disabled) return'))
    assert.ok(feedback.includes('if(!crash&&body.isEmpty()&&score==0)return'))
    assert.ok(feedback.includes('crash&&!consent.isChecked()'))
    assert.ok(feedback.includes('.put("rating",rating==0?null:rating)'))
    assert.ok(!feedback.includes('mailto:'))
    assert.ok(!library.includes('ReaderNews'))
    for (const lang of ['ru','en']) assert.doesNotMatch(read('app/src/main/assets/privacy-' + lang + '.txt'), /@gmail/)
})
