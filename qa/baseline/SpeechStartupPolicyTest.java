package com.voicetxt.reader;

public class SpeechStartupPolicyTest {
    static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    public static void main(String[] args){
        SpeechStartupBuffer fast=new SpeechStartupBuffer();fast.begin(1000);fast.textReady(30);fast.prepared(30,180,3000,1180);fast.begin(1180);fast.textReady(60);
        check(fast.ready(1,3000,false,1190),"Fast model unnecessarily waits for 3 clips");
        SpeechStartupBuffer shortTitle=new SpeechStartupBuffer();shortTitle.begin(1000);shortTitle.textReady(4);shortTitle.prepared(4,200,500,1200);shortTitle.begin(1200);shortTitle.textReady(100);
        check(!shortTitle.ready(1,500,false,1210),"Short title starts while next long clip cannot be prepared");
        shortTitle.prepared(100,400,8000,1600);shortTitle.begin(1600);shortTitle.textReady(30);check(shortTitle.ready(2,8500,false,1610),"Sufficient two-clip buffer should start");
        SpeechStartupBuffer slow=new SpeechStartupBuffer();slow.begin(1000);slow.textReady(40);slow.prepared(40,2500,1500,3500);slow.begin(3500);slow.textReady(40);
        check(!slow.ready(1,1500,false,3510)&&!slow.ready(2,3000,false,3510),"Slow model loses conservative buffering");check(slow.ready(3,4500,false,3510),"Slow model waits beyond bounded start buffer");
        SpeechStartupBuffer translated=new SpeechStartupBuffer();translated.begin(1000);translated.textReady(20);translated.prepared(20,100,2000,1100);translated.begin(1100);
        check(!translated.ready(1,2000,false,1110),"Untranslated next chunk assumed cheap");check(translated.ready(1,2000,true,1110),"Finished short book cannot start");check(!translated.ready(0,0,true,1110),"Empty queue started");
        String[] samples={"夜幕渐渐降临在宁静的山谷，远处的灯火映着缓缓流动的河水，我们沿着小路向前走去，听着晚风轻轻吹过树梢，心里感到十分平静。","繁體中文的閱讀正在繼續，山間的微風輕輕吹過樹梢，大家一起沿著小路向前走去。","In the quiet morning, the sunlight slowly warmed the room, and she opened the book to continue the story.","静かな朝の部屋に光が差し込み、彼女は机の上の本を手に取り、昨日の物語を読み続けました。","조용한 아침에 햇살이 방 안으로 들어왔고, 그녀는 책을 펼쳐 이야기를 읽기 시작했습니다.","Dans le calme du matin, la lumière éclairait doucement la pièce, et elle ouvrit son livre.","Am ruhigen Morgen fiel das Licht ins Zimmer, und sie öffnete das Buch, um weiterzulesen.","Durante la tranquila mañana, la luz entraba en la habitación, y ella abrió su libro.","Na tranquilidade da manhã, a luz iluminava o quarto, e ela abriu o livro para continuar.","Тихим утром солнце освещало комнату, и она открыла книгу, чтобы продолжить чтение.","في الصباح الهادئ دخل الضوء إلى الغرفة، وفتحت كتابها لتكمل قراءة الحكاية.","शांत सुबह में कमरे में धूप आ रही थी। उसने अपनी किताब खोली और कहानी पढ़ने लगी।","Pada pagi yang tenang, cahaya menyinari ruangan, dan ia membuka buku untuk membaca.","Trong buổi sáng yên tĩnh, ánh sáng chiếu vào phòng, và cô mở sách để tiếp tục đọc.","ในเช้าวันที่เงียบสงบ แสงแดดส่องเข้ามาในห้อง เธอเปิดหนังสือและอ่านเรื่องราวต่อไป"};
        int original=SpeechSegmenter.end(samples[0],0,samples[0].length()),first=SpeechSegmenter.firstEnd(samples[0],0,original);check(first<original&&samples[0].charAt(first-1)=='，',"First clause not naturally shortened");
        for(String sample:samples){StringBuilder joined=new StringBuilder();int at=0;while(at<sample.length()){int end=at==0?SpeechSegmenter.firstEnd(sample,at,sample.length()):SpeechSegmenter.end(sample,at,sample.length());check(end>at&&end<=sample.length(),"Non-progressing chunk");joined.append(sample,at,end);at=end;}check(joined.toString().equals(sample),"Language text lost or duplicated");}
        String decimals="The report contains 12,345.67 units, and Dr. Smith will review the results carefully.";int boundary=SpeechSegmenter.firstEnd(decimals,0,decimals.length());check(!decimals.substring(0,boundary).endsWith("12,")&&!decimals.substring(0,boundary).endsWith("Dr."),"Numbers or abbreviations cut");
        System.out.println("PASS: fast/slow/adaptive buffer, short-title protection, unknown translation, short book, natural first clause and lossless text coverage in 15 languages");
    }
}
