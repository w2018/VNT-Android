// VNT VPN 服务（运行于 :vpn 进程）与 UI 进程的跨进程接口
package com.w2018.vnt.android.service;

import com.w2018.vnt.android.service.IVntCallback;

interface IVntService {
    /** 以配置 JSON 启动组网（VpnService.prepare 已由 UI 侧完成）；运行中调用表示热重启 */
    void start(String profileJson);

    /** 以新配置重启组网（保存并应用当前运行中的配置） */
    void restart(String profileJson);

    /** 停止组网 */
    void stop();

    /** 获取最近一次状态快照 JSON */
    String getSnapshot();

    /** 请求立即采样并推送一次最新快照（页面切入/手动刷新时调用） */
    oneway void refreshSnapshot();

    /** 设置 UI 刷新间隔（省电模式 5000ms，普通 1000ms） */
    void setPollInterval(int intervalMs);

    /** 省电模式：仅降低界面/通知刷新频率，不影响后台连接与唤醒锁 */
    void setPowerSaving(boolean enabled);

    /** 查询对端 NAT 信息（JSON 或 "null"） */
    String getPeerNatInfo(String ip);

    void registerCallback(IVntCallback callback);

    void unregisterCallback(IVntCallback callback);
}