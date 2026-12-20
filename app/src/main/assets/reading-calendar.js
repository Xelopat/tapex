import {locale,t} from './i18n.js'
import {elapsedLabel} from './reading-pace.js'
import {dayKey,shiftDay,weekStart,monthStart,summarize} from './reading-journal.js'

const $=id=>document.getElementById(id)
const duration=ms=>ms?elapsedLabel(ms):t('calendar_empty')
export function connectCalendar(journal,showDialog){
    const grid=$('calendar-grid')
    let days,today,selected,period
    const format=options=>new Intl.DateTimeFormat(locale,options)
    const month=format({month:'long',year:'numeric'})
    const full=format({day:'numeric',month:'long',year:'numeric'})
    const short=format({day:'numeric',month:'short'})
    const weekday=format({weekday:'short'})
    function paint(){
        const current=summarize(days,selected,period)
        const previous=summarize(days,selected,period,-1)
        const first=monthStart(selected),next=monthStart(selected,1)
        $('calendar-month').textContent=month.format(first)
        $('month-next').disabled=next>today
        $('calendar-today').disabled=+selected===+today
        const monday=weekStart(first)
        const cells=[]
        for(let i=0;i<7;i++){
            const label=document.createElement('span')
            label.textContent=weekday.format(shiftDay(monday,i))
            label.setAttribute('aria-hidden','true')
            cells.push(label)
        }
        // Fill only the weeks that contain dates in the selected month.
        const end=shiftDay(weekStart(shiftDay(next,-1)),7)
        for(let date=monday;date<end;date=shiftDay(date,1)){
            const button=document.createElement('button')
            const ms=days.get(dayKey(date))?.ms??0
            button.textContent=date.getDate()
            button.disabled=date>today
            button.classList.toggle('outside',date<first||date>=next)
            button.classList.toggle('included',period==='week'&&date>=current.start&&date<current.end)
            button.setAttribute('aria-pressed',String(+date===+selected))
            if(+date===+today)button.setAttribute('aria-current','date')
            button.setAttribute('aria-label',t('calendar_entry',full.format(date),duration(ms)))
            if(ms){
                const level=Math.min(1,.2+ms/3600000)
                button.classList.add('has-time')
                button.style.setProperty('--activity',level)
                button.style.setProperty('--tint',Math.round(level*24)+'%')
            }
            button.onclick=()=>{selected=date;paint();grid.querySelector('[aria-pressed=true]').focus({preventScroll:true})}
            cells.push(button)
        }
        grid.style.setProperty('--weeks',(cells.length-7)/7)
        grid.replaceChildren(...cells)
        for(const button of $('calendar-period').children)
            button.setAttribute('aria-pressed',String(button.dataset.period===period))
        const range=period==='day'?full.format(selected):period==='month'?month.format(first):
            short.format(current.start)+' – '+short.format(shiftDay(current.end,-1))
        $('calendar-range').textContent=range
        $('calendar-duration').textContent=duration(current.ms)
        $('calendar-pace').textContent=current.speed==null?'—':t('reading_speed',current.speed)
        const notes=[]
        if(period!=='day')notes.push(t('calendar_active',current.active))
        if(current.speed!=null&&previous.speed!=null){
            const diff=current.speed-previous.speed
            notes.push(t('calendar_trend_'+period,(diff>0?'+':'')+diff))
        }else if(current.ms&&current.speed==null)notes.push(t('calendar_hint'))
        else notes.push(t('calendar_info'))
        $('calendar-trend').textContent=notes.join('\n')
    }
    let midnightTimer
    function refresh(){
        clearTimeout(midnightTimer)
        const now=new Date(),date=shiftDay(now,0)
        if(+selected===+today)selected=date
        today=date
        days=journal.snapshot()
        const midnight=new Date(now.getFullYear(),now.getMonth(),now.getDate()+1)
        midnightTimer=setTimeout(()=>{refresh();paint()},midnight-now+100)
    }
    $('reading-calendar').addEventListener('close',()=>clearTimeout(midnightTimer))
    $('open-calendar').onclick=()=>{
        refresh()
        selected=today
        period='day'
        paint()
        showDialog($('reading-calendar'))
    }
    $('calendar-today').onclick=()=>{refresh();selected=today;paint()}
    for(const n of [-1,1])$('month-'+(n<0?'prev':'next')).onclick=()=>{
        const last=shiftDay(monthStart(selected,n+1),-1)
        const day=Math.min(last.getDate(),selected.getDate())
        const date=shiftDay(monthStart(selected,n),day-1)
        selected=date>today?today:date
        paint()
    }
    for(const button of $('calendar-period').children)button.onclick=()=>{
        period=button.dataset.period
        paint()
    }
}
