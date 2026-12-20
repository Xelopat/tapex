// Civil dates stay in the local day in which the interval was recorded.
const prefix='reading-day:'
const sourceKey='reading-journal-source'
export const privateSource='000000000000000000000000'
export const goalKey='reading-goal-minutes'
export const validGoal=n=>Number.isInteger(n)&&n>=0&&n<=1440

export function goalProgress(ms,goal){
    if(!validGoal(goal)||!goal)return null
    const minutes=Math.floor(ms/60000)
    return {minutes,complete:minutes>=goal,fraction:Math.min(1,ms/(60000*goal))}
}
const pad=n=>String(n).padStart(2,'0')
export const dayKey=date=>date.getFullYear()+'-'+pad(date.getMonth()+1)+'-'+pad(date.getDate())
export const shiftDay=(d,n)=>new Date(d.getFullYear(),d.getMonth(),d.getDate()+n,12)
export const monthStart=(d,n=0)=>new Date(d.getFullYear(),d.getMonth()+n,1,12)
export const weekStart=d=>shiftDay(d,-((d.getDay()+6)%7))
export function periodBounds(d,period,offset=0){
    if(period==='month')return [monthStart(d,offset),monthStart(d,offset+1)]
    const size=period==='week'?7:1
    const start=shiftDay(size===7?weekStart(d):d,offset*size)
    return [start,shiftDay(start,size)]
}

export function isJournalKey(key){
    if(!/^reading-day:\d{4}-\d{2}-\d{2}$/.test(key))return false
    const day=key.slice(prefix.length)
    const date=new Date(day+'T00:00:00Z')
    return Number.isFinite(date.getTime())&&date.toISOString().slice(0,10)===day
}
export function validDay(value){
    if(!value||typeof value!=='object'||Array.isArray(value))return false
    const entries=Object.entries(value)
    return entries.length>0&&entries.every(([id,row])=>{
        if(!/^[a-f0-9]{24}$/.test(id)||!Array.isArray(row)||row.length!==3)return false
        const [ms,sum,count]=row
        return row.every(Number.isSafeInteger)&&ms>=0&&ms<=7*86400000&&count>=0&&count<=200000&&
            sum>=40*count&&sum<=1000*count
    })
}

// Monotonic totals per installation. Restoring the same backup cannot double
// time or speed samples, even if it has also visited another device.
export function mergeDay(local,incoming){
    const result={...local}
    for(const [id,[ms,sum,count]] of Object.entries(incoming)){
        const [oldMs,oldSum,oldCount]=result[id]??[0,0,0]
        result[id]=[Math.max(oldMs,ms),count>oldCount?sum:oldSum,Math.max(oldCount,count)]
    }
    return result
}
function readDay(storage,key){
    const raw=storage.getItem(prefix+key)
    if(!raw)return {}
    const data=JSON.parse(raw)
    if(!validDay(data))throw new Error('Invalid reading day')
    return data
}
export class ReadingJournal {
    constructor(storage){
        this.storage=storage
        this.pending=new Map()
    }
    get goal(){
        const value=Number(this.storage.getItem(goalKey))
        return validGoal(value)?value:0
    }
    set goal(minutes){
        if(!validGoal(minutes))throw new RangeError('Invalid reading goal')
        this.storage.setItem(goalKey,String(minutes))
    }
    add(day,ms,speed){
        const row=this.pending.get(day)??[0,0,0]
        row[0]+=ms
        if(speed!=null){row[1]+=Math.round(speed);row[2]++}
        this.pending.set(day,row)
    }
    interval(start,ms){
        while(ms>0){
            const date=new Date(start)
            const midnight=new Date(date.getFullYear(),date.getMonth(),date.getDate()+1).getTime()
            const chunk=Math.min(ms,midnight-start)
            this.add(dayKey(date),chunk)
            start+=chunk
            ms-=chunk
        }
    }
    sample(speed,date=new Date()){
        if(Number.isFinite(speed)&&speed>=40&&speed<=1000)this.add(dayKey(date),0,speed)
    }
    flush(){
        if(!this.pending.size)return
        let id=this.localOnly?privateSource:this.storage.getItem(sourceKey)
        if(!/^[a-f0-9]{24}$/.test(id)){
            id=Array.from(crypto.getRandomValues(new Uint8Array(12)),n=>n.toString(16).padStart(2,'0')).join('')
            this.storage.setItem(sourceKey,id)
        }
        for(const [day,delta] of this.pending){
            const rows=readDay(this.storage,day)
            const old=rows[id]??[0,0,0]
            rows[id]=delta.map((n,i)=>n+old[i])
            if(!validDay(rows))throw new Error('Invalid reading counters')
            this.storage.setItem(prefix+day,JSON.stringify(rows))
            this.pending.delete(day)
        }
    }
    day(date){
        const day={ms:0,sum:0,count:0}
        for(const [ms,sum,count] of Object.values(readDay(this.storage,date))){
            day.ms+=ms
            day.sum+=sum
            day.count+=count
        }
        return day
    }
    snapshot(){
        const days=new Map()
        for(let i=0;i<this.storage.length;i++){
            const key=this.storage.key(i)
            if(!isJournalKey(key))continue
            const date=key.slice(prefix.length)
            days.set(date,this.day(date))
        }
        return days
    }
}
export function summarize(days,date,period,offset=0){
    const [start,end]=periodBounds(date,period,offset)
    let ms=0,sum=0,count=0,active=0
    for(let d=start;d<end;d=shiftDay(d,1)){
        const day=days.get(dayKey(d))
        if(!day)continue
        ms+=day.ms
        if(day.ms>0)active++
        sum+=day.sum
        count+=day.count
    }
    return {start,end,ms,active,speed:count>=2?Math.round(sum/count):null}
}

// The library receives totals only. There are no titles, paths or daily
// records in the result passed out of the reader's storage.
export function annualReading(days,today=new Date()){
    const years={}
    for(const [date,day] of days){
        if(!day.ms||date>dayKey(today))continue
        const year=date.slice(0,4)
        const record=years[year]??={ms:0,days:0}
        record.ms+=day.ms
        record.days++
    }
    return years
}
