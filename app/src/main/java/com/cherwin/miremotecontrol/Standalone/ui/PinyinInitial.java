package com.cherwin.miremotecontrol.Standalone.ui;

import java.util.HashMap;
import java.util.Map;

/**
 * 品牌名首字母（A-Z 分组用）：英文取首个字母大写，汉字查内置拼音首字母表，
 * 数字/符号开头跳过取其后首个字母或汉字（如 3M→M、10moons→M），
 * 未收录汉字与无字母/汉字的名字归 '#' 组（排最后）。
 *
 * <p>汉字表覆盖 assets 码库全部品牌名首字（1675 个品牌条目、356 个汉字首字，
 * 2026-12-28 由脚本提取品牌索引用字后按拼音手工映射），另补少量常见字/繁体字。
 * 码库新增品牌若首字未收录会落入 '#' 组，不会丢失。</p>
 */
public final class PinyinInitial {
    private static final Map<Character, Character> TABLE = new HashMap<>();

    static {
        // 按首字母分组的汉字串（同一字只出现一次）。
        put('A', "奥安爱艾澳阿");
        put('B', "佰保倍冰北博巴布宝宾必暴柏比波白百碧贝边阪霸铂蝙步坂本爆");
        put('C', "创川常彩晨春朝成诚陈船灿創長廠长");
        put('D', "东丹冬帝大多戴德迪达鼎蒂电稻第盾岛度電谛");
        put('E', "尔俄");
        put('F', "丰发富方福锋风飞法飛風");
        put('G', "光古国广歌格根港赣咕冠高關國");
        put('H', "华哈好宏弘惠慧汇汉海瀚画皇皓盒禾红虹豁轰韩霍黄鸿环嗨航華");
        put('J', "久九京今佳健吉嘉坚捷敬景晶机杰极架江将家伽矩矶精菊菁集金炬加機");
        put('K', "凯卡可孔库康开快昆柯看科酷開");
        put('L', "丽乐兰利力凉拉朗理灵莲莱蓝路郎骆雷龙联浪罗稜领凌樂聯");
        put('M', "名咪墨慕摩明梅梦满漫牡美芒茗迈马麦魔米門馬");
        put('N', "内尼纳纽诺南");
        put('O', "欧讴");
        put('P', "品拍普盘翩苹鹏平牌坡");
        put('Q', "七企其启奇恰清青");
        put('R', "人如容日瑞睿荣锐");
        put('S', "三上世丝双史山帅声实施时数桑森水深申生狮索绅苏萨诗视韶顺首胜塞燧神赛斯聲視松");
        put('T', "台同图天太拓汤泰特糖统腾通題");
        put('W', "万五伟威完微我沃瓦王维网雾唯湾问萬問");
        put('X', "兄先夏希小幸新旭星欣熊翔现西雪鑫厦喜鲜");
        put('Y', "一云亚亿以伊优余友右宇宜悦忆扬永影樱玉移约迎远逸野阳雅音英羽耀月易印越雲杨");
        put('Z', "中兆卓尊展志珍真芝钻钟正佐智洲");
    }

    private PinyinInitial() {}

    private static void put(char initial, String chars) {
        for (int i = 0; i < chars.length(); i++) {
            TABLE.put(chars.charAt(i), initial);
        }
    }

    /** @return 品牌名分组首字母 'A'-'Z'，无法归组时为 '#'。 */
    public static char initialOf(String name) {
        if (name == null) return '#';
        String trimmed = name.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 'A' && c <= 'Z') return c;
            if (c >= 'a' && c <= 'z') return (char) (c - 'a' + 'A');
            if (c >= '一' && c <= '鿿') {
                Character initial = TABLE.get(c);
                return initial == null ? '#' : initial.charValue();
            }
            // 数字/符号/空格：跳过，继续找首个字母或汉字。
        }
        return '#';
    }

    /** 分组排序键：A-Z 在前，'#' 最后。 */
    public static int orderOf(char initial) {
        return initial == '#' ? 26 : initial - 'A';
    }
}
