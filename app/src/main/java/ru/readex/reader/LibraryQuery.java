package ru.readex.reader;

/** Prepared once per input change. No splitting or allocating per title token. */
final class LibraryQuery {
    static final int NONE=100;
    private static final String EN="\u0060qwertyuiop[]asdfghjkl;'zxcvbnm,./";
    private static final String RU="ёйцукенгшщзхъфывапролджэячсмитьбю.";
    private final String[] terms,swapped;
    private final boolean tolerate;

    LibraryQuery(String input){
        String q=CatalogRules.normalize(input);
        terms=q.isEmpty()?new String[0]:q.split("\\s+");
        swapped=new String[terms.length];
        tolerate=q.length()<=128&&terms.length<=10;
        if(tolerate)for(int i=0;i<terms.length;i++)swapped[i]=layout(terms[i]);
    }

    private static String layout(String term){
        if(term.length()<2)return null;
        boolean latin=false,russian=false;
        for(int i=0;i<term.length();i++){
            char c=term.charAt(i);
            if(c>='a'&&c<='z')latin=true;
            if(c>='а'&&c<='я')russian=true;
        }
        if(latin==russian)return null;
        String from=latin?EN:RU,to=latin?RU:EN;
        StringBuilder alt=new StringBuilder(term.length());
        for(int i=0;i<term.length();i++){
            char c=term.charAt(i);
            int k=from.indexOf(c);
            alt.append(k<0?c:to.charAt(k));
        }
        return alt.toString().replace('ё','е');
    }

    int rank(String normalized){
        int score=0;
        for(int i=0;i<terms.length;i++){
            String term=terms[i],alt=swapped[i];
            if(normalized.contains(term))continue;
            if(alt!=null&&normalized.contains(alt)){score=Math.max(score,1);continue;}
            if(!tolerate||term.length()<4||!similar(normalized,term,alt))return NONE;
            score=2;
        }
        return score;
    }

    private static boolean similar(String text,String term,String alt){
        for(int i=0;i<term.length();i++)if(!Character.isLetter(term.charAt(i))&&
            (alt==null||!Character.isLetter(alt.charAt(i))))return false;
        int n=text.length(),len=term.length();
        for(int start=0,end;start<n;start=end){
            while(start<n&&!Character.isLetter(text.charAt(start)))start++;
            end=start;
            while(end<n&&Character.isLetter(text.charAt(end)))end++;
            int size=end-start;
            if(size<4||Math.abs(size-len)>1)continue;
            if(oneEdit(term,text,start,size)||alt!=null&&oneEdit(alt,text,start,size))return true;
        }
        return false;
    }

    // One insertion, deletion, substitution or adjacent transposition.
    static boolean oneEdit(String q,String text,int start,int length){
        int n=q.length(),i=0;
        if(Math.abs(length-n)>1)return false;
        while(i<n&&i<length&&q.charAt(i)==text.charAt(start+i))i++;
        if(i==n||i==length)return true;
        if(n>length)return q.regionMatches(i+1,text,start+i,length-i);
        if(n<length)return q.regionMatches(i,text,start+i+1,n-i);
        if(q.regionMatches(i+1,text,start+i+1,n-i-1))return true;
        return i+1<n&&q.charAt(i)==text.charAt(start+i+1)&&q.charAt(i+1)==text.charAt(start+i)
            &&q.regionMatches(i+2,text,start+i+2,n-i-2);
    }
}
