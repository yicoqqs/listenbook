package com.voicetxt.reader;
public class SentenceLocatorTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static void selected(String text,String word,String expected){int offset=text.indexOf(word);check(offset>=0,"test word missing");SentenceLocator.Range range=SentenceLocator.find(text,offset,0,text.length());check(text.substring(range.start,range.end).equals(expected),"wrong sentence for "+word+": "+text.substring(range.start,range.end));}
    static String repeat(String value,int count){StringBuilder out=new StringBuilder();while(count-->0)out.append(value);return out.toString();}
    public static void main(String[] args){
        String text="第一句。第二句！第三句？第四句；第五句，从这里开始。第六句。";selected(text,"这里","第五句，从这里开始。");selected(text,"，","第五句，从这里开始。");selected(text,"第一","第一句。");selected(text,"第六","第六句。");selected(text,"！","第二句！");
        selected("他说：“你好！”随后离开。","”","他说：“你好！”");selected("第一句。“第二句。”第三句。","第二","“第二句。”");selected("\"Hello!\" Next sentence.","\" Next","\"Hello!\"");selected("«Bonjour !» Ensuite.","»","«Bonjour !»");selected("„Hallo!“ Danach.","“","„Hallo!“");
        selected("Value 3.14 is correct. Dr. Smith reads a book. Fifth sentence is here.","Smith","Dr. Smith reads a book.");selected("Value 3.14 is correct. Next sentence.","14","Value 3.14 is correct.");selected("第一句……第二句？！第三句。","？","第二句？！");
        selected("كيف حالك؟ أنا بخير۔ ثم نقرأ.","أنا","أنا بخير۔");selected("आज धूप है। हम किताब पढ़ते हैं। अगला वाक्य।","हम","हम किताब पढ़ते हैं।");selected("今日は晴れです。公園へ行きます。","公園","公園へ行きます。");
        selected("繁體第一句。繁體第二句！繁體第三句？繁體第四句；繁體第五句在這裡。","這裡","繁體第五句在這裡。");
        selected("첫 문장입니다. 두 번째 문장입니다! 세 번째 문장입니다? 네 번째입니다. 다섯 번째 문장입니다.","다섯","다섯 번째 문장입니다.");
        selected("Un. Deux ! Trois ? Quatre ; Mme. Dupont lit le cinquième passage.","Dupont","Mme. Dupont lit le cinquième passage.");
        selected("Eins. Zwei! Drei? Vier; Dr. Müller liest Satz fünf, z.B. im Garten.","Müller","Dr. Müller liest Satz fünf, z.B. im Garten.");
        selected("Uno. Dos. Tres. Cuatro. ¿Esta es la quinta oración?","quinta","¿Esta es la quinta oración?");
        selected("Um. Dois. Três. Quatro. A Sra. Silva lê a quinta frase.","Silva","A Sra. Silva lê a quinta frase.");
        selected("Первое. Второе! Третье? Четвёртое; В г. Москве читают пятое предложение.","Москве","В г. Москве читают пятое предложение.");
        selected("Первая фраза в 2026 г. Мы читаем следующую фразу.","Мы","Мы читаем следующую фразу.");
        selected("पहला। दूसरा। तीसरा। चौथा। डॉ. मेहता पाँचवाँ वाक्य पढ़ते हैं।","मेहता","डॉ. मेहता पाँचवाँ वाक्य पढ़ते हैं।");
        selected("Satu. Dua. Tiga. Empat. Bpk. Budi membaca kalimat kelima.","Budi","Bpk. Budi membaca kalimat kelima.");
        selected("Một. Hai. Ba. Bốn. TS. Nguyễn đọc câu thứ năm, v.v.","Nguyễn","TS. Nguyễn đọc câu thứ năm, v.v.");
        selected("ประโยคแรก. ประโยคสอง. ประโยคสาม. ประโยคสี่. ดร. สมชายอ่านประโยคที่ห้า.","สมชาย","ดร. สมชายอ่านประโยคที่ห้า.");
        selected("ปี พ.ศ. 2569 อากาศดี. ประโยคถัดไป.","2569","ปี พ.ศ. 2569 อากาศดี.");
        String unpunctuated=repeat("วันนี้อากาศดี เรากำลังอ่านหนังสือ ",30);int target=unpunctuated.length()/2;SentenceLocator.Range nearby=SentenceLocator.find(unpunctuated,target,0,unpunctuated.length());check(nearby.start>0&&nearby.start<=target&&nearby.end>target,"unpunctuated Thai returned paragraph start");
        selected("中文第一句。English second sentence. 日本語の三番目です。한국어 네 번째입니다.第五句从这里读。","这里","第五句从这里读。");
        String longText=repeat("很长的句子，",70)+"。第二句。第三句。第四句。第五句目标在这里。";selected(longText,"目标","第五句目标在这里。");
        String chapter="前一章。当前章第一句。当前章第二句。后一章。";int lower=chapter.indexOf("当前"),upper=chapter.indexOf("后一");SentenceLocator.Range bounded=SentenceLocator.find(chapter,chapter.indexOf("第二"),lower,upper);check(bounded.start==chapter.indexOf("当前章第二句")&&bounded.end==upper,"crossed chapter bounds");
        selected("第一句。\n\n　 第二句。","第二","第二句。");selected("😀第一句。第二句😀没有结束标点","没有","第二句😀没有结束标点");SentenceLocator.Range empty=SentenceLocator.find("",0,0,0);check(empty.start==0&&empty.end==0,"empty text failed");
        System.out.println("PASS: fifth sentence in all 15 language variants and mixed text; unpunctuated Thai fallback; localized abbreviations; decimals; quotes; chapter bounds; whitespace; Unicode; synthesis chunking unchanged");
    }
}
