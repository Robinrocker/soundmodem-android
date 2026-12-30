# 06_SoundModem 接口契约（Rust BFSK 声波调制解调器 ↔ Kotlin/Compose 赛博电报前端）

本项目是「手机软件 Rust 重写实验」第 6 站：**离线声波 FSK 隔空传小纸条（SoundModem）**，不连网、不连蓝牙，直接通过扬声器/麦克风进行带 CRC-16 校验的声波数据传输。

## 目录分工
- 后端（Codex / Rust）：`rust-core/`（纯 Rust 帧封包 + CRC-16/CCITT + 连续相位 BFSK 调制 + 流式 Goertzel 解调 + JNI 导出 `libsoundmodem_core.so`）
- 前端（Claude / Android Compose）：`android-app/`（Jetpack Compose 赛博无线电终端 UI + AudioTrack 发射 + AudioRecord 监听 + 帧协议透视 + JNI 桥接）

## 包名与 JNI 桥接类
- Android 包名：`local.soundmodem`
- Native 桥接单例：`local.soundmodem.nativebridge.SoundModemNative`
- 加载库名：`System.loadLibrary("soundmodem_core")`

## 频段模式约定（`bandMode: Int`）
- `0` = **复古声波（Audible）**：Space(0) = `1400 Hz`，Mark(1) = `2200 Hz`，波特率 `25 bps`（每比特 40 ms，人耳清晰可闻，抗环境噪音极强）
- `1` = **高频隐蔽（Near-Ultrasonic）**：Space(0) = `15500 Hz`，Mark(1) = `16800 Hz`，波特率 `20 bps`（每比特 50 ms，多数成年人几乎听不见）

## 物理帧格式
`[前导同步 0xAA, 0xAA] + [帧同步字 0x7E, 0xA5] + [载荷长度 1 字节 (1..128)] + [UTF-8 载荷 N 字节] + [CRC-16/CCITT-FALSE 2 字节大端]`（每字节 MSB-first 发送）

## JNI 方法签名（双方严格对齐）

```kotlin
package local.soundmodem.nativebridge

object SoundModemNative {
    /**
     * 将 UTF-8 文本（自动截断至最多 128 字节）封包并调制为连续相位 BFSK PCM float32 波形（幅值约 ±0.85，首尾 5ms 淡入淡出防爆音）。
     * @param text 待发送文本
     * @param bandMode 0=Audible(1400/2200Hz), 1=Near-Ultrasonic(15500/16800Hz)
     * @param sampleRate 采样率（默认 48000）
     * @return PCM float32 波形数组；空文本返回空数组
     */
    external fun modulateText(text: String, bandMode: Int, sampleRate: Int): FloatArray

    /**
     * 向 Rust 内部流式 Goertzel 解调状态机推送一帧麦克风 PCM float32 音频（建议 1024 或 2048 采样）。
     * @return JSON 状态字符串（永不返回 null 或抛异常）：
     * {
     *   "markEnergy": 0.72,       // Mark(1) 频点归一化能量 0.0..1.0
     *   "spaceEnergy": 0.14,      // Space(0) 频点归一化能量 0.0..1.0
     *   "snrDb": 14.2,            // 估算双频信噪比 dB
     *   "carrierLock": true,      // 是否检测到有效 BFSK 载波
     *   "state": "RECEIVING",     // "IDLE" | "SYNCING" | "RECEIVING" | "DECODED"
     *   "rxBytes": 12,            // 当前帧已接收字节数
     *   "expectedBytes": 24,      // 当前帧期望载荷字节数（未同步为 0）
     *   "decodedText": "",        // 若本帧刚好完成且 CRC-16 通过，返回解码后的 UTF-8 文本；否则为空字符串
     *   "crcErrors": 0            // 累计 CRC 校验失败次数
     * }
     */
    external fun pushAudioFrame(samples: FloatArray, sampleRate: Int, bandMode: Int): String

    /**
     * 重置内部流式解调器状态与缓冲。
     */
    external fun resetDemodulator()

    /**
     * 生成帧协议透视 JSON（供「帧协议透视」页展示前导码、载荷十六进制、CRC-16 与预计耗时）。
     * @return JSON：
     * {
     *   "payloadBytes": 11,
     *   "totalFrameBytes": 18,
     *   "durationSec": 5.76,
     *   "crc16Hex": "A3F2",
     *   "preambleHex": "AA AA 7E A5",
     *   "payloadHex": "48 65 6C 6C 6F ...",
     *   "truncated": false
     * }
     */
    external fun inspectFrame(text: String, bandMode: Int): String

    /**
     * 物理层环回自检：在 Rust 内部将 text 调制成声波，注入指定水平高斯/白噪声（noiseLevel 0.0..0.5），
     * 再送入独立解调器还原，验证端到端物理层正确性。
     * @return JSON：
     * {
     *   "ok": true,
     *   "decodedText": "Hello Rust!",
     *   "matched": true,
     *   "sampleCount": 276480,
     *   "elapsedMs": 12.4
     * }
     */
    external fun loopbackTest(text: String, bandMode: Int, sampleRate: Int, noiseLevel: Float): String
}
```

## 约束与验收标准
1. 线程安全：`rust-core` 流式解调器使用 `Mutex` 保护，任意畸形输入/空数组/0 采样率安全处理不 panic。
2. `rust-core` 通过 `cargo test`（验证双频段 Audible 与 Near-Ultrasonic 端到端调制→加噪→解调 100% 还原中英文 UTF-8 文本、CRC-16 篡改必检出、流式分块推送任意切片大小都能稳定解码），并使用本机 NDK `$ANDROID_NDK_HOME` 直接编出 `rust-core/dist/arm64-v8a/libsoundmodem_core.so`。
3. `android-app` 从 `../rust-core/dist/arm64-v8a/` 直接加载 `.so`，缺库时优雅降级为 Kotlin Mock 并显示 `Demo Mode`，有库时显示 `Native FSK`；仅在用户点「开始监听」时申请 `RECORD_AUDIO` 权限，开屏发射页与环回测试零权限即可立即可玩！
4. 宿主机编译目标：`minSdk = 29`，`targetSdk = 35`，`arm64-v8a`，安装至Android arm64 真机实测。
