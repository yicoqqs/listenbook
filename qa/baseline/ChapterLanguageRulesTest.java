package com.voicetxt.reader;
public class ChapterLanguageRulesTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args){
        check(ChapterProgress.fraction(9000,9000,10001)==0,"chapter start must be zero");
        check(ChapterProgress.fraction(9500,9000,10001)==.5f,"chapter midpoint");
        check(ChapterProgress.position(.5f,9000,10001)==9500,"seek relative to chapter");
        check(ChapterProgress.position(1,9000,10001)==10000,"seek cannot cross chapter");
        check(ChapterProgress.position(-1,9000,10001)==9000,"negative clamp");
        check(ChapterProgress.fraction(10000,9000,10001)==1,"last character is chapter end");
        check(ChapterProgress.fraction(50,50,51)==0,"one character chapter");
        check(ChapterProgress.position(1,50,51)==50,"one character seek");
        check(!LanguageRules.compatible(1,"my")&&!LanguageRules.compatible(2,"my"),"Burmese cannot describe Han or Latin text");
        String[] languages={"zh","ja","ko","en","fr","de","es","pt","id","vi","ru","ar","hi","th"};int[] groups={1,1,3,2,2,2,2,2,2,2,4,5,6,7};
        for(int i=0;i<languages.length;i++)check(LanguageRules.compatible(groups[i],languages[i]),"supported language rejected: "+languages[i]);
        check(LanguageRules.explicit(1,"漢字とかなです","").equals("ja"),"kana detection");
        check(LanguageRules.explicit(1,"第一章 山间的风","zh").equals("zh"),"Chinese heading hint");
        check(LanguageRules.fallback(1,"唔").equals("zh"),"Chinese interjection fallback");
        check(LanguageRules.explicit(3,"안녕하세요","").equals("ko"),"Hangul detection");
        check(LanguageRules.explicit(7,"สวัสดี","").equals("th"),"Thai detection");
        check(LanguageRules.compatible(8,"my"),"actual unsupported Burmese must remain distinguishable");
        check(LanguageRules.explicit(2,"Bonjour","fr").equals("fr"),"Latin source hint");
        check(!LanguageRules.compatible(2,"zh"),"no Latin-to-Chinese classification");
        System.out.println("PASS: chapter progress/seek boundaries; 15 language variants; script-compatible candidates; Burmese false-positive rejection; kana/Hangul/Thai; source hints; actual unsupported Burmese preserved");
    }
}
