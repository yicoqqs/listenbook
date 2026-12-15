package com.voicetxt.reader;
import java.util.*;
public class SpeechSegmenterTest {
    static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    static void first(String text,String expected){int end=SpeechSegmenter.end(text,0,text.length());check(text.substring(0,end).equals(expected),"wrong boundary: "+text.substring(0,end));}
    static String repeat(String text,int n){StringBuilder out=new StringBuilder();while(n-->0)out.append(text);return out.toString();}
    public static void main(String[] args){
        first("你好。下一句。","你好。");first("他说：“你好！”随后离开。","他说：“你好！”");first("他说……然后离开。","他说……");first("你好？！下一句。","你好？！");first("你好.下一句。","你好.");first("Hello... Next sentence.","Hello...");first("\"Hello!\" Next.","\"Hello!\"");
        String near=repeat("文",77)+"，下一小句。下一句话。";first(near,repeat("文",77)+"，下一小句。");
        String extended=repeat("文",90)+"。下一句。";first(extended,repeat("文",90)+"。");
        String clauses=repeat("文",60)+"，"+repeat("字",60)+"，"+repeat("句",60)+"。";first(clauses,repeat("文",60)+"，");
        String ahead=repeat("文",110)+"，"+repeat("字",60)+"。";first(ahead,repeat("文",110)+"，");
        first("The value is 3.14 and the price is 1,234.56. Next sentence.","The value is 3.14 and the price is 1,234.56.");first("Dr. Smith is here. Next sentence.","Dr. Smith is here.");first("J. Smith arrived. Next sentence.","J. Smith arrived.");
        String chapter="本章正文。下一章文字。";check(SpeechSegmenter.end(chapter,0,5)==5,"crossed chapter limit");
        List<String> inputs=Arrays.asList(near,extended,clauses,ahead,repeat("中文😀没有标点",1000),repeat("English words with spaces ",1000),"很短。\n还有一句……\"结束!\"",repeat("a",600));
        for(String text:inputs){StringBuilder rebuilt=new StringBuilder();for(int at=0;at<text.length();){int end=SpeechSegmenter.end(text,at,text.length());check(end>at&&end<=text.length(),"no progress/range");check(end==text.length()||!Character.isHighSurrogate(text.charAt(end-1)),"split surrogate pair");rebuilt.append(text,at,end);at=end;}check(rebuilt.toString().equals(text),"lost or duplicated characters");}
        System.out.println("PASS: punctuation near old cutoff; comma fallback; sentence lookahead; quotes; ellipses; decimal/thousands; abbreviations; English word boundaries; Unicode; chapter limits; full exact coverage");
    }
}
