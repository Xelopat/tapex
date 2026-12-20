import {parse,collapse,compare} from './vendor/fol/epubcfi.js'

// Use the start of the visible range. The end changes when the font changes.
function point(position){
    let anchor
    if(position.cfi){
        try{anchor=collapse(parse(position.cfi))}catch{}
    }
    return {index:position.index,offset:position.offset??0,anchor}
}

function order(a,b){
    if(a.index!==b.index)return a.index-b.index
    if(a.anchor&&b.anchor)return compare(a.anchor,b.anchor)
    return a.offset-b.offset
}

export function bookmarkNeighbors(bookmarks,position,sections){
    const here=point(position)
    let before,after
    for(const bookmark of bookmarks){
        const p=bookmark.position
        if(bookmark.unlocated||!Number.isInteger(p?.index)||p.index<0||p.index>=sections)continue
        const candidate=point(p)
        const direction=order(candidate,here)
        if(direction<0&&(!before||order(candidate,before.point)>0))before={point:candidate,bookmark}
        if(direction>0&&(!after||order(candidate,after.point)<0))after={point:candidate,bookmark}
    }
    return [before?.bookmark,after?.bookmark]
}

// Undo only the newly saved quote, never another copy or a subsequently edited note.
export function quoteUndoIndex(notes,created){
    if(!created?.noteId||!created.quote)return -1
    return notes.findIndex(note=>note.noteId===created.noteId&&note.quote===created.quote&&
        !note.note&&!note.tags?.length)
}
