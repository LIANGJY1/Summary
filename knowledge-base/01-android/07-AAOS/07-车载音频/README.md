# 第 7 篇　车载音频

2 章、27 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

## 本篇章节

- [第 30 章　CarAudioService](01-CarAudioService.md)（23 题）　音区、上下文与设备、配置校验与版本迁移、路由与乘员映射、音量组与按键、焦点并发与压低、短音效与混音、音源识别与收音机
- [第 31 章　音频联调](02-音频联调.md)（4 题）　音频通路、并发与恢复

## 逐题目录

### [第 30 章　CarAudioService](01-CarAudioService.md)

#### 30.1　音区、上下文与设备

- [Q1　CarAudioService 在 Android 音频链路中负责什么？](01-CarAudioService.md#第1节　音区、上下文与设备)
- [Q2　如何按 AudioControl HAL 版本判断车载控制能力？](01-CarAudioService.md#第1节　音区、上下文与设备)
- [Q3　如何读懂 AAOS 13 的车载音频配置？](01-CarAudioService.md#第1节　音区、上下文与设备)
- [Q4　CarAudioContext 如何将 usage 归类？](01-CarAudioService.md#第1节　音区、上下文与设备)

#### 30.2　配置校验与版本迁移

- [Q5　哪些配置错误会导致 AAOS 13 音区校验失败？](01-CarAudioService.md#第2节　配置校验与版本迁移)
- [Q6　从 AAOS 13 升级到 14 时要核对哪些音区能力？](01-CarAudioService.md#第2节　配置校验与版本迁移)

#### 30.3　路由与乘员映射

- [Q7　CarAudioService 怎样把 context 路由到 bus？](01-CarAudioService.md#第3节　路由与乘员映射)
- [Q8　指定焦点音区后，播放流会自动切换音区吗？](01-CarAudioService.md#第3节　路由与乘员映射)
- [Q9　“音源在副驾屏，却从主驾扬声器出声”应按什么顺序查？](01-CarAudioService.md#第3节　路由与乘员映射)

#### 30.4　音量组与按键

- [Q10　音量组索引如何换算成设备增益？](01-CarAudioService.md#第4节　音量组与按键)
- [Q11　AAOS 13 的物理音量键如何选择音量组？](01-CarAudioService.md#第4节　音量组与按键)
- [Q12　音量组静音、调到最低与全局静音有何区别？](01-CarAudioService.md#第4节　音量组与按键)

#### 30.5　焦点并发与压低

- [Q13　CONCURRENT 为何仍可能让原持焦者失焦？](01-CarAudioService.md#第5节　焦点并发与压低)
- [Q14　多个持焦者同时存在时如何裁决新请求？](01-CarAudioService.md#第5节　焦点并发与压低)
- [Q15　车外系统（雷达、ECU）的声音怎样进入 Android 焦点裁决？](01-CarAudioService.md#第5节　焦点并发与压低)
- [Q16　CarDucking 如何选择需要临时降低音量的设备？](01-CarAudioService.md#第5节　焦点并发与压低)
- [Q17　导航和音乐共用扬声器时，怎样只压低音乐？](01-CarAudioService.md#第5节　焦点并发与压低)

#### 30.6　短音效与混音

- [Q18　车机短音效如何选择 AudioAttributes 用途？](01-CarAudioService.md#第6节　短音效与混音)
- [Q19　点击音效与音乐“混声、压低、暂停、拒绝”分别是哪层决定的？](01-CarAudioService.md#第6节　短音效与混音)
- [Q20　系统点击音为什么通常不会抢走音乐焦点？](01-CarAudioService.md#第6节　短音效与混音)
- [Q21　为什么“焦点授予”仍可能无声，“焦点失败”却可能听见声？](01-CarAudioService.md#第6节　短音效与混音)

#### 30.7　音源识别与收音机

- [Q22　当前音源为何不等于焦点持有者？](01-CarAudioService.md#第7节　音源识别与收音机)
- [Q23　FM 收音机如何在硬件混音时参与 Android 音频焦点？](01-CarAudioService.md#第7节　音源识别与收音机)

### [第 31 章　音频联调](02-音频联调.md)

#### 31.1　音频通路

- [Q1　软件路由正确但扬声器无声，下一步查哪里？](02-音频联调.md#第1节　音频通路)
- [Q2　如何验证声道与座位没有接反？](02-音频联调.md#第1节　音频通路)

#### 31.2　并发与恢复

- [Q3　通话结束后音乐恢复了，为什么音量仍然很低？](02-音频联调.md#第2节　并发与恢复)
- [Q4　唤醒后第一段提示音丢失，如何验证功放就绪时序？](02-音频联调.md#第2节　并发与恢复)
