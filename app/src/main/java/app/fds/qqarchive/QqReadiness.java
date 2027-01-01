package app.fds.qqarchive;

/** Only OS and package metadata. A general platform capability never implies QQ consent. */
public final class QqReadiness {
    private QqReadiness(){}
    public static String describe(String client, int api, Boolean service, Boolean permission,
                                  Boolean plugin, boolean selected){
        String qq=client==null||client.trim().isEmpty()?"当前用户下未查到版本":client.trim();
        String system=api<36?"系统低于 Android 16，未检查 AppFunctions":
            service==null?"系统服务状态未知":!service?"系统未提供 AppFunctions":
            permission==null?"无法核实 FDS 调用权限":
            !permission?"FDS 未获跨应用调用权限":"已检测到基础权限，尚未验证系统允许名单或 QQ 支持";
        String model=plugin==null?"插件状态未知":!plugin?"本地插件不可用或签名不匹配":
            !selected?"当前角色未选本地模型":"已选本地模型，下方可试跑";
        return "QQ 直接接入 · 未接通\n此页的实时收件、历史查询和代发均未启用。授权服务状态见「个人 QQ · 后台收发与记录」。\n\n"+
            "QQ 版本  "+qq+"\nAndroid API  "+api+"\n"+system+"\n本地模型  "+model+
            "\n\n下方仅使用虚构对话，不读取聊天，不会发送。";
    }
}
