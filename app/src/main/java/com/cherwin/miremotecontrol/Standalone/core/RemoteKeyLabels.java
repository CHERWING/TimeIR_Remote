package com.cherwin.miremotecontrol.Standalone.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 固定码按键名的统一中文显示（全 App 共用一张表：遥控页、定时页、匹配页）。
 *
 * <p>码库键名多为英文（tv/zoom/pip…），这里按全码库出现频率收录常用键中文名；
 * 大小写、下划线/连字符/空格变体归一化后匹配（FF/ff、TV/tv、sound_mode/sound mode）。
 * 未收录的厂商私有键原样显示，功能不受影响。映射只改界面文字，不参与红外编码。</p>
 */
public final class RemoteKeyLabels {
    private static final Map<String, String> LABELS = createLabels();

    /** 常用键排序（越靠前越常用），全部按键/更多按键列表按此排。 */
    private static final String[] ORDER = {
            "power", "mute", "vol+", "vol-", "ch+", "ch-", "up", "down", "left", "right",
            "ok", "enter", "back", "return", "home", "menu", "input", "source", "exit",
            "play", "pause", "stop", "ff", "rew", "next", "previous", "record",
            "info", "display", "guide", "timer", "sleep", "last", "favorites",
            "red", "green", "yellow", "blue", "tv", "tv av", "av", "hdmi",
    };

    private RemoteKeyLabels() {}

    /** 归一化键名：小写、下划线/连字符转空格、合并空白。 */
    public static String normalize(String key) {
        if (key == null) return "";
        return key.trim().toLowerCase(Locale.ROOT)
                .replace('_', ' ').replace('-', ' ')
                .replaceAll("\\s+", " ");
    }

    /** 原始键名对应的中文标题，未知键返回原值。 */
    public static String labelFor(String key) {
        if (key == null || key.isBlank()) return "未命名控制";
        String mapped = LABELS.get(normalize(key));
        return mapped != null ? mapped : key.trim();
    }

    /** 排序权重：常用键靠前，数字键次之，其余最后。 */
    public static int sortRank(String key) {
        String n = normalize(key);
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i].equals(n)) return i;
        if (n.matches("[0-9]")) return 100 + (n.charAt(0) - '0');
        if (n.matches("num[0-9]")) return 100 + (n.charAt(3) - '0');
        return 1000;
    }

    private static Map<String, String> createLabels() {
        // 键名=中文，分号分隔；键名写归一化形式（小写、空格分隔）
        String data =
                "power=电源;poweron=开机;shutdown=关机;boot=开机;"
                + "vol+=音量+;vol-=音量-;volume+=音量+;volume-=音量-;mute=静音;"
                + "sound=声音;sound mode=声音模式;sound channel=声道;audio=音频;"
                + "surround=环绕声;stereo=立体声;nicam=丽音;sap=副音频;language=语言;"
                + "sound effects=音效;effect=音效;"
                + "ch+=频道+;ch-=频道-;channel+=频道+;channel-=频道-;"
                + "program up=频道+;program down=频道-;channel list=频道列表;list=列表;"
                + "last=回看;recall=回看;look back=回看;favorites=收藏;favorite=收藏;"
                + "guide=节目单;program guide=节目单;e p g=节目单;"
                + "up=向上;down=向下;left=向左;right=向右;ok=确认;enter=确认;"
                + "back=返回;return=返回;exit=退出;menu=菜单;home=主页;"
                + "input=信号源;source=信号源;input 1=信号源1;input 2=信号源2;"
                + "tv=电视;tv av=电视/AV;av=AV;hdmi=HDMI;hdmi1=HDMI1;hdmi2=HDMI2;"
                + "component=分量;video=视频;video1=视频1;video2=视频2;"
                + "vga=VGA;vga pc=电脑;computer=电脑;pc=电脑;dtv=数字电视;"
                + "livetv=直播电视;global tv=全球电视;tuner=调谐器;tuner input=调谐输入;"
                + "signal=信号;tv sys=电视制式;"
                + "play=播放;pause=暂停;stop=停止;next=下一项;previous=上一项;pre=上一项;"
                + "ff=快进;rew=快退;fast forward=快进;rewind=快退;slow play=慢放;"
                + "repeat=重复;random=随机;record=录制;eject=出仓;angle=角度;"
                + "subtitle=字幕;caption=字幕;title=标题;dvd=DVD;cd=CD;vcr=录像机;vcr1=录像机1;"
                + "usb=USB;usb dmp=USB播放;usb display=USB显示;multimedia=多媒体;"
                + "vod=点播;browse=浏览;search=搜索;search for=搜索;"
                + "page up=上页;page down=下页;page +=上页;"
                + "info=信息;display=显示;display information=信息;freeze=画面冻结;still=静止;"
                + "picture=图像;picture mode=图像模式;graphic mode=图像模式;image=图像;"
                + "pic=图像格式;formats=格式;scale=画面比例;aspect=画面比例;aspect ratio=画面比例;"
                + "zoom=缩放;zoom up=放大;zoom down=缩小;screen enlarging=放大;narrow screen=窄屏;"
                + "hdtv=高清;3d=3D;figure effect=图像效果;"
                + "pip=画中画;pip+=画中画+;pip-=画中画-;pip swap=画中画切换;pipswap=画中画切换;"
                + "pp=画中画切换;pip move=画中画移动;pip input=画中画信号源;pipoff=关闭画中画;"
                + "tv swap=主副画面切换;swap=切换;"
                + "brightness+=亮度+;brightness-=亮度-;bright=亮度;"
                + "red=红色键;green=绿色键;yellow=黄色键;blue=蓝色键;"
                + "timer=定时;sleep=睡眠;time=时间;clock=时钟;time select=定时选择;"
                + "channel digit change=位数切换;--=位数切换;"
                + "set=设置;setup=设置;options=选项;function=功能;mode=模式;"
                + "automatic=自动;normal=正常;selection=选择;cancel=取消;clear=清除;"
                + "delete=删除;reset=复位;apply=应用;help=帮助;child lock=童锁;"
                + "shortcuts=快捷方式;hotkeys=快捷键;cloud assistant=云助手;"
                + "voice=语音;voice system=语音系统;mouse=鼠标;game=游戏;game radio=游戏;"
                + "screensaver=屏保;ads=广告;auto sync=自动同步;"
                + "teletext=图文电视;texthold=图文保持;texton=图文开;textoff=图文关;"
                + "program=节目;programme=节目;radio=收音机;radios=收音机;music=音乐;"
                + "temperature up=温度+;temperature down=温度-;wind speed=风速;fanspeed=风速;"
                + "fanspeed+=风速+;fanspeed-=风速-;shake wind=扫风;wind type=风向;anion=负离子;"
                + "light=灯光;lights off=关灯;all lights=全开灯;night lights=夜灯;"
                + "high=高;medium=中;low=低";
        Map<String, String> v = new HashMap<>();
        for (String pair : data.split(";")) {
            int eq = pair.indexOf('=');
            if (eq > 0) v.put(normalize(pair.substring(0, eq)), pair.substring(eq + 1));
        }
        return Map.copyOf(v);
    }
}
