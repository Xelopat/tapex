package ru.readex.reader;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Search providers often match only a contiguous phrase. Check broader results locally. */
final class CatalogQuery {
    static final int UNRELATED=100;
    private static final Pattern EXTENSION=Pattern.compile("(?iu)\\.(?:fb2(?:\\.zip)?|epub|mobi|azw3|pdf|djvu|txt|cbz|cbr)$");
    private static final Set<String> SKIP=new HashSet<>(Arrays.asList(
        "и","в","во","на","из","по","о","об","с","со","к","а","у","за","для","the","of","and","a","in","to"));
    final String text,key;
    final Set<String> volumes;
    private final List<String> words;
    private final boolean literal;

    CatalogQuery(String input){
        String original=input.trim();
        // Keep explicit OPDS/Calibre expressions intact, including field filters.
        literal=original.length()>256||original.contains(":")||original.contains("=")||original.startsWith("\"");
        String cleaned=literal?original:CoverSearch.clean(EXTENSION.matcher(original).replaceFirst(""));
        text=cleaned.isEmpty()?original:cleaned;
        key=CatalogBooks.key(text);
        volumes=volumes(text,"");
        String terms=volumes.isEmpty()?key:CatalogBooks.key(CoverSearch.VOLUME.matcher(text).replaceAll(" "));
        words=new ArrayList<>(new LinkedHashSet<>(Arrays.asList(terms.split(" "))));
        words.removeIf(w->w.isEmpty()||SKIP.contains(w));
    }

    // A collected edition can contain both "Часть 1" and "том 13".
    private static Set<String> volumes(String title,String seriesIndex){
        Set<String> result=new HashSet<>();
        Matcher m=CoverSearch.VOLUME.matcher(title);
        while(m.find()){
            String kind=m.group(1).toLowerCase(Locale.ROOT);
            if(kind.startsWith("vol"))kind="том";
            if(kind.equals("book"))kind="книга";
            result.add(kind+" "+CoverSearch.normalizeNumber(m.group(2)));
        }
        if(result.isEmpty()&&!seriesIndex.isEmpty()){
            String number=CoverSearch.normalizeNumber(seriesIndex);
            result.add("том "+number);
            result.add("книга "+number);
        }
        return result;
    }

    List<String> alternatives(){
        if(literal||words.isEmpty()||words.size()>12)return Collections.emptyList();
        List<String> anchors=new ArrayList<>(words);
        anchors.removeIf(w->w.length()<3||!Character.isLetter(w.codePointAt(0)));
        anchors.sort(Comparator.comparingInt(String::length).reversed());
        Set<String> choices=new LinkedHashSet<>();
        String spaced=CoverSearch.query(text);
        if(!spaced.equalsIgnoreCase(text))choices.add(spaced);
        if(choices.isEmpty()&&!key.equalsIgnoreCase(text)&&!key.isEmpty())choices.add(key);
        for(String anchor:anchors){
            if(!anchor.equalsIgnoreCase(text))choices.add(anchor);
            if(choices.size()>=2)break;
        }
        if(anchors.size()==1&&anchors.get(0).length()>=5){
            String word=anchors.get(0);
            choices.add(word.substring(0,Math.max(4,word.length()-2)));
        }
        List<String> result=new ArrayList<>(choices);
        return result.subList(0,Math.min(2,result.size()));
    }

    int rank(Opds.Entry row){
        String name=CatalogBooks.key(CoverSearch.clean(row.title));
        if(key.isEmpty())return UNRELATED;
        if(!volumes.isEmpty()&&!volumes(row.title,row.volume).containsAll(volumes))return UNRELATED;
        if(name.equals(key))return 0;
        if(literal||words.size()>12)return UNRELATED;
        if(!row.author.isEmpty()&&CoverSearch.sameAuthor(text,row.author))return 1;
        if(name.startsWith(key+" "))return 2;
        if(words.isEmpty())return volumes.isEmpty()?UNRELATED:3;
        String fields=name+" "+CatalogBooks.key(row.author+" "+row.series);
        String[] parts=fields.split(" +");
        int penalty=0;
        for(String word:words){
            int best=UNRELATED;
            for(String part:parts){
                if(word.equals(part)){best=0;break;}
                if(word.length()>=3&&part.startsWith(word))best=Math.min(best,2);
                else if(word.length()>=5&&part.length()>=4&&LibraryQuery.oneEdit(word,part,0,part.length()))best=Math.min(best,5);
            }
            if(best==UNRELATED)return UNRELATED;
            penalty+=best;
        }
        return 3+penalty;
    }

    void order(Opds.Page page,boolean filter){
        for(Opds.Entry row:page.rows)row.searchRank=rank(row);
        if(filter)page.rows.removeIf(row->row.searchRank==UNRELATED);
        page.rows.sort(Comparator.comparingInt(row->row.searchRank));
    }
}
