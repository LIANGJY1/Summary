# 第 5 篇　视频编解码

1 章、9 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

## 本篇章节

- [第 15 章　MediaCodec](01-MediaCodec.md)（9 题）　解码输出与播放路径、能力判断与内存预算

## 逐题目录

### [第 15 章　MediaCodec](01-MediaCodec.md)

#### 15.1　解码输出与播放路径

- [Q1　用了 SurfaceView 的视频就一定走硬件 overlay 吗？](01-MediaCodec.md#第1节　解码输出与播放路径)
- [Q2　MediaCodec 如何控制输出缓冲区的呈现时间？](01-MediaCodec.md#第1节　解码输出与播放路径)
- [Q3　tunneled playback 需要哪些条件？](01-MediaCodec.md#第1节　解码输出与播放路径)
- [Q4　Media3 会因解码掉帧自动降码率吗？](01-MediaCodec.md#第1节　解码输出与播放路径)

#### 15.2　能力判断与内存预算

- [Q5　设备运行 Android 17 就能播放 VVC 吗？](01-MediaCodec.md#第2节　能力判断与内存预算)
- [Q6　如何判断设备是否支持目标 APV 码流？](01-MediaCodec.md#第2节　能力判断与内存预算)
- [Q7　视频播放的内存大头在哪，怎么用 LoadControl 给缓冲设预算？](01-MediaCodec.md#第2节　能力判断与内存预算)
- [Q8　同分辨率的两段视频体积差 4 倍，怎么定位并压缩？](01-MediaCodec.md#第2节　能力判断与内存预算)
- [Q9　ExoPlayer 的 pause 与 release 内存差异有多大？](01-MediaCodec.md#第2节　能力判断与内存预算)
