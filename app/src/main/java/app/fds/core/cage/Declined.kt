package app.fds.core.cage

/**
 * 公开说过不接受 AI 操作界面的应用。FDS 默认不读它们的屏幕，也不在里面点击、输入；用户可以逐个解除。
 * 打开这些应用、读取它们的通知不受影响：开发者拒绝的是替人操作界面，不是不让人用。
 *
 * 和用户自己加的禁令不同：前面是什么应用认不出来时，不因为这份名单停下，否则很多游戏和部分机型会什么都点不了。
 *
 * 名字取自豆包手机助手公布的「最新拒绝操作应用清单」（见 [AS_OF]）。只收能对应到包名的；支付宝和银行已在固定禁止里；
 * 微信输入法、搜狗输入法不收，键盘会出现在所有应用里。
 */
internal object Declined {
    const val AS_OF = "2026 年 10 月 21 日"

    private const val LIST = """
微信 com.tencent.mm
企业微信 com.tencent.wework
QQ com.tencent.mobileqq
QQ音乐 com.tencent.qqmusic
QQ浏览器 com.tencent.mtt
QQ邮箱 com.tencent.androidqqmail
QQ空间 com.qzone
QQ同步助手 com.tencent.qqpim
微信读书 com.tencent.weread
公众号助手 com.tencent.mp
元宝 com.tencent.hunyuan.app.chat
腾讯视频 com.tencent.qqlive
腾讯会议 com.tencent.wemeet.app
腾讯文档 com.tencent.docs
腾讯新闻 com.tencent.news
腾讯体育 com.tencent.qqsports
腾讯微视 com.tencent.weishi
腾讯地图 com.tencent.map
腾讯自选股 com.tencent.portfolio
腾讯手机管家 com.tencent.qqpimsecure
腾讯手游加速器 com.tencent.cmocmna
应用宝 com.tencent.android.qqdownloader
全民K歌 com.tencent.karaoke
酷狗音乐 com.kugou.android
酷狗概念版 com.kugou.android.lite
起点读书 com.qidian.QDReader
虎牙直播 com.duowan.kiwi
王者荣耀 com.tencent.tmgp.sgame
王者营地 com.tencent.gamehelper.smoba
和平精英 com.tencent.tmgp.pubgmhd
英雄联盟手游 com.tencent.lolm
掌上英雄联盟 com.tencent.qt.qtl
淘宝 com.taobao.taobao
天猫 com.tmall.wireless
闲鱼 com.taobao.idlefish
点淘 com.taobao.live
1688 com.alibaba.wireless
饿了么 me.ele
盒马 com.wudaokou.hippo
菜鸟 com.cainiao.wireless
飞猪 com.taobao.trip
大麦 cn.damai
优酷 com.youku.phone
钉钉 com.alibaba.android.rimet
高德地图 com.autonavi.minimap
哈啰 com.jingyao.easybike
夸克 com.quark.browser
夸克网盘 com.quark.clouddrive
UC浏览器 com.UCMobile
书旗小说 com.shuqi.controller
千问 com.aliyun.tongyi
阿里云 com.alibaba.aliyun
快手 com.smile.gifmaker
快手极速版 com.kuaishou.nebula
快影 com.kwai.videoeditor
可灵AI com.kwai.kling
AcFun tv.acfundanmaku.video
Kwai com.kwai.video
SnackVideo com.kwai.bulldog
美团 com.sankuai.meituan
美团外卖 com.sankuai.meituan.takeoutnew
大众点评 com.dianping.v1
猫眼 com.sankuai.movie
萤石云视频 com.videogo
知乎 com.zhihu.android
小红书 com.xingin.xhs
拼多多 com.xunmeng.pinduoduo
唯品会 com.achievo.vipshop
DeepSeek com.deepseek.chat
Kimi com.moonshot.kimichat
WPS cn.wps.moffice_eng
扫描全能王 com.intsig.camscanner
百度地图 com.baidu.BaiduMap
滴滴 com.sdu.didi.psnger
滴滴企业版 com.didi.es.psngr
去哪儿 com.Qunar
航旅纵横 com.umetrip.android.msky.app
中国国航 com.rytong.airchina
华住会 com.htinns
58同城 com.wuba
BOSS直聘 com.hpbr.bosszhipin
智联招聘 com.zhaopin.social
脉脉 com.taou.maimai
陌陌 com.immomo.momo
探探 com.p1.mobile.putong
虎扑 com.hupu.games
雪球 com.xueqiu.android
汽车之家 com.cubic.autohome
岚图汽车 com.voyah.fassistant
网易云音乐 com.netease.cloudmusic
喜马拉雅 com.ximalaya.ting.android
芒果TV com.hunantv.imgo.activity
TapTap com.taptap
Keep com.gotokeep.keep
潮汐 io.moreless.tide
超级课程表 com.xtuone.android.syllabus
米家 com.xiaomi.smarthome
石头 com.roborock.smart
WiFi万能钥匙 com.snda.wifilocating
WiFi万能钥匙 com.wifitutu
中国移动 com.greenpoint.android.mc10086.activity
中国联通 com.sinovatech.unicom.ui
中国电信 com.ct.client
"""

    /** 包名 → 清单里的名字。 */
    val apps: Map<String, String> = LIST.trim().lines().associate { it.substringAfterLast(' ') to it.substringBeforeLast(' ') }

    /** 写给智能体看的理由。tool 是被拦下的工具。 */
    fun why(pkg: String, tool: String): String = "「${apps[pkg] ?: pkg}」公开说过不接受 AI 操作它的界面，FDS 默认不读它的屏幕，也不在里面点击、输入。" +
        (if (tool == "ai_app.ask") "可以改用 web.ask_ai 问网页版的 AI。" else "可以替用户打开它，里面的步骤请用户自己来。") +
        "不要换其他方式，也不要申请解除；用户想放开时，会自己在「设置 → AI 权限 → 权限管理 → 全局禁令」里解除。"
}
