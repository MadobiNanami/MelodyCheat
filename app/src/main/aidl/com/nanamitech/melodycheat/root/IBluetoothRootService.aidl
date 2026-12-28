// 主进程与 UID=0 BluetoothRootService 之间的特权蓝牙 IPC 契约。
package com.nanamitech.melodycheat.root;

import com.nanamitech.melodycheat.root.AudioStreamSnapshot;
import com.nanamitech.melodycheat.root.PolicyResult;
import com.nanamitech.melodycheat.root.RestoreConfigParam;

interface IBluetoothRootService {
    boolean isRootServiceReady();
    AudioStreamSnapshot getAudioStreamSnapshot(String mac);
    PolicyResult applyLowLatencyAudioPolicy(String mac, int mode, int preferredLowBufferCodec);
    PolicyResult restoreAudioPolicy(String mac, in RestoreConfigParam restoreParam);
    String collectBluetoothDiagnostics(String mac);
    List<String> detectRfcommConflict();
}
