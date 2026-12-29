// VNT VPN 服务回调（服务进程 :vpn → UI 进程）
package com.w2018.vnt.android.service;

interface IVntCallback {
    void onSnapshot(String snapshotJson);
}