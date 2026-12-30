package ru.gamebot.platform.service;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Партнёрские ссылки игр: из бота игрок идёт сразу к партнёру, мимо афиши (30.12.2026, владелец).
 *  Ссылки - копия GAMES из games-landing/public/index.html (площадка igro-afisha.online): поменял там - поменяй здесь.
 *  War Thunder, Enlisted, Crossout идут через /go/ на афише: там проверка страны по IP (из России и СНГ ссылка не открывается). */
public final class AfishaLinks {
    private static final Map<String, String> LINKS = Map.ofEntries(
            Map.entry("rodina", "https://bjpql.com/g/mq2d9srlu1cd14f00964cbb5e52c776552a58ee6/?erid=2bL9aMPo2e49hMef4rqUtWH3qT&subid={REF}"),
            Map.entry("jade", "https://ntzgd.com/g/27ul8ovc7tcd14f00964a49dc6de22ca9c698555/?erid=2bL9aMPo2e49hMef4phyrH4SW3&subid={REF}"),
            Map.entry("dragonegg", "https://cafxq.com/g/cqjemxkr3dcd14f0096441c9d9f4dcc8050f4092/?erid=2bL9aMPo2e49hMef4piUxfcCAj&subid={REF}"),
            Map.entry("pathofdoom", "https://vxrlm.com/g/foyo7syqokcd14f00964edfe30d83735087ee5c0/?erid=2bL9aMPo2e49hMef4rqU6rRVjD&subid={REF}"),
            Map.entry("demonslayer", "https://uhtkc.com/g/goluga585bcd14f009644ab8bfef273cadb080db/?erid=2bL9aMPo2e49hMef4rqU6rRVev&subid={REF}"),
            Map.entry("armored", "https://xcdus.com/g/7x107yej5d0e3efda4ee0494f7cbc5/?erid=2bL9aMPo2e49hMef4rqUSJeQ8n&subid={REF}"),
            Map.entry("pathofdoompc", "https://ujhjj.com/g/ydr2mpd4ngcd14f00964e2b223a7c3af897a21c5/?erid=2bL9aMPo2e49hMef4rqU6rRVex&subid={REF}"),
            Map.entry("eldenquest", "https://twnfz.com/g/mgkxpyer9ycd14f009646a1c5f8198ef32b5f8e6/?erid=2bL9aMPo2e49hMef4piUcxXPpv&subid={REF}"),
            Map.entry("demonseal", "https://rcpsj.com/g/g3nc5v97focd14f0096436f2951e962b60502e55/?erid=2bL9aMPo2e49hMef4rrTyYFjmw&subid={REF}"),
            Map.entry("demonsealandroid", "https://yynbx.com/g/ys8jz4y6hucd14f00964afba50247a5326e684c3/?erid=2bL9aMPo2e49hMef4rrTyYFjmu&subid={REF}"),
            Map.entry("sigilflame", "https://ujhjj.com/g/ywfg9yqhu2cd14f00964d50966820fa747034b77/?erid=2bL9aMPo2e49hMef4rrU6DEBxm&subid={REF}"),
            Map.entry("akmaira", "https://uhtkc.com/g/k9rohkcqnucd14f00964320a60ab2d1c7d28a5b2/?erid=2bL9aMPo2e49hMef4rqymom9DV&subid={REF}"),
            Map.entry("demonslayerandroid", "https://lsuix.com/g/i06o923ew7cd14f009640d243241e7fbd4bc724a/?erid=2bL9aMPo2e49hMef4rqU6rRVew&subid={REF}"),
            Map.entry("sigilflamepc", "https://rcpsj.com/g/am201699gccd14f0096436ea0fc0495e8113b1dd/?erid=2bL9aMPo2e49hMef4rrU6Hf9N4&subid={REF}"),
            Map.entry("amazing", "https://rzekl.com/g/txwwmat2wx0e3efda4eec065b8a873cafad31500/?erid=2bL9aMPo2e49hMef4pfym3SuLK&subid={REF}"),
            Map.entry("evolve", "https://xmknb.com/g/ilvfzhs26xcd14f0096461e800f2bd/?erid=2bL9aMPo2e49hMef4piV5BfNfR&subid={REF}"),
            Map.entry("malinovka", "https://xcdus.com/g/c5e9n6r3ew0e3efda4eec5c964748a/?erid=MvGzQC98w3Z1gMq1pRgkzi9d&subid={REF}"),
            Map.entry("gta5rp", "https://ewwhk.com/g/lcugwhskqo0e3efda4ee5d4a1082ef4978125d13/?erid=2bL9aMPo2e49hMef4rrTyk8eAj&subid={REF}"),
            Map.entry("darkgenesis2", "https://ujhjj.com/g/xu3h6t3fzfcd14f00964b0b25d884cf50675c5e2/?erid=2bL9aMPo2e49hMef4rqy6YaAjr&subid={REF}"),
            Map.entry("arizona", "https://yynbx.com/g/1lgrgp7n47cd14f0096401fc893038/?erid=2bL9aMPo2e49hMef4rqyKUjESu&subid={REF}"),
            Map.entry("throne", "https://dkfrh.com/g/xbynl45ruscd14f00964850c939935897cc7e7c8/?erid=2bL9aMPo2e49hMef4rrTyZkjGp&subid={REF}"),
            Map.entry("lineage2", "https://zmgig.com/g/n7umdwkrfucd14f00964048192dd10/?erid=2bL9aMPo2e49hMef4rrU6DEBtM&subid={REF}"),
            Map.entry("lostark", "https://ficca2021.com/g/xv8wkx2q4tcd14f009643cb67d624dc8355730c0/?erid=25H8d7vbP8SRTvJ4WQksxm&subid={REF}"),
            Map.entry("lineage2essence", "https://ntzgd.com/g/xzz64rd0vycd14f00964837ab4d4a3/?erid=2bL9aMPo2e49hMef4rrU6DEBtN&subid={REF}"),
            Map.entry("archeage", "https://axavl.com/g/luxumuh1tvcd14f00964aaab9cf6adc3d15362f1/?erid=25H8d7vbP8SRTvGaCbaBq7&subid={REF}"),
            Map.entry("pointblank", "https://kpwfp.com/g/8md3dxkdpocd14f009647e4d33cf33/?erid=2bL9aMPo2e49hMef4rrU6EgqF1&subid={REF}"),
            Map.entry("bladesoul", "https://ogsib.com/g/adeq5y3xqxcd14f009647f401bfbf3/?erid=2bL9aMPo2e49hMef4rrU6EgqF4&subid={REF}"),
            Map.entry("allods", "https://codeaven.com/g/pw3myei9htcd14f00964a4713a8ace02dabe850f/?erid=5jtCeReNwxHpfQTGQVAJcnX&subid={REF}"),
            Map.entry("atomicheart", "https://rzekl.com/g/ky2n1t1o3kcd14f0096447ed6832c6937d428ecd/?erid=5jtCeReNwxHpfQTFQqS8mWE&subid={REF}"),
            Map.entry("blackdesert", "https://yynbx.com/g/59gafoaa76cd14f00964ca5dd41dfd/?erid=2bL9aMPo2e49hMef4rrU6Egprt&subid={REF}"),
            Map.entry("ragnarok", "https://vxrlm.com/g/fm6euhkqxmcd14f00964b2f1326fa8/?erid=2bL9aMPo2e49hMef4rrU6EgqF3&subid={REF}"),
            Map.entry("perfectworld", "https://thevospad.com/g/n82rdw1vwmcd14f00964b40c87fa907bc508b43c/?erid=25H8d7vbP8SRTvKYhjM2Vz&subid={REF}"),
            Map.entry("zveromorf", "https://ytebb.com/g/skr2vbg7sfcd14f009641ee6b3de7ed1babcba5b/?erid=2bL9aMPo2e49hMef4rrUYLMXEU&subid={REF}"),
            Map.entry("zveromorfweb", "https://wpmsx.com/g/5c753k720qcd14f00964383c3ccbe1ccd91cfd58/?erid=2bL9aMPo2e49hMef4rrUYLMXET&subid={REF}"),
            Map.entry("nextrp", "https://zmgig.com/g/yog728vijmcd14f00964f0d389d68d06b13bd6bf/?erid=MvGzQC98w3Z1gMq1oSV73txX&subid={REF}"),
            Map.entry("warthunder", "https://igro-afisha.online/go/warthunder?subid={REF}"),
            Map.entry("enlisted", "https://igro-afisha.online/go/enlisted?subid={REF}"),
            Map.entry("crossout", "https://igro-afisha.online/go/crossout?subid={REF}"));

    private static final Pattern SHOWCASE = Pattern.compile("https://igro-afisha\\.(?:pages\\.dev|online)/\\?tg=\\{TG_ID\\}#([a-z0-9]+)");

    private AfishaLinks() {}

    /** Заменяет в тексте ссылки на афишу ссылками партнёра с кодом игрока; игры, которых в списке нет, остаются как были. */
    public static String direct(String text, String code) {
        Matcher m = SHOWCASE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String link = LINKS.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(link == null ? m.group() : link.replace("{REF}", code)));
        }
        m.appendTail(out);
        return out.toString();
    }
}
