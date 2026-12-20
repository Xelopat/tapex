import test from 'node:test'
import assert from 'node:assert/strict'
import {pdfLines,pdfParagraphs} from '../../app/src/main/assets/pdf-text.js'

const part=(text,x,y,w=100,h=10)=>({x,y,w,h,text})
const page=items=>pdfLines(items,400,600)

test('PDF reconstructs words and joins line-break hyphenation without mixing paragraphs',()=>{
    const body=page([part('На',15,90,11),part('краю',30,90,20),part('леса рас-',54,90,60),
        part('пустились цветы.',15,102,100),part('Следующий абзац.',15,136)])
    assert.deepEqual(pdfParagraphs(body),['На краю леса распустились цветы.','Следующий абзац.'])
})

test('PDF reads the full left column first, including under a shared heading',()=>{
    const terms=[part('Общее название',35,80,330,16)]
    for(let i=0;i<4;i++){
        terms.push(part('Справа'+i,210,110+i*12,154))
        terms.push(part('Слева'+i,36,110+i*12,154))
    }
    assert.deepEqual(pdfParagraphs(page(terms)),['Общее название','Слева0 Слева1 Слева2 Слева3','Справа0 Справа1 Справа2 Справа3'])
})

test('PDF removes running headers and page numbers only at edges',()=>{
    const book=i=>page([part('Сборник '+i,15,20),part('Сборник '+i,15,100),part(String(i),180,586)])
    assert.deepEqual(pdfParagraphs(book(10),[book(9),book(11)]),['Сборник 10'])
    assert.deepEqual(pdfParagraphs(page([])),[])
    assert.deepEqual(pdfParagraphs(page([part('Новый заголовок',20,35)]),[book(9)]),['Новый заголовок'])
})

test('PDF recognizes dense multi-column tables and keeps ordinary paragraphs as text',()=>{
    const grid=page(Array.from({length:6},(_,i)=>[20,140,270].map(x=>part(String(i),x,100+i*15,50))).flat())
    assert.equal(grid.table,true)
    assert.equal(page([part('Одна строка',20,130)]).table,false)
})
