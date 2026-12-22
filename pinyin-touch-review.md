# 26 键拼音纠错的下一轮实验

依据本地 Android、libime 和 chinese-addons 工作树的静态审阅。以下行号对应审阅时版本。未运行真机或训练，所有收益均待测。

## 从一条输入开始

用同一组居中触点输入 huanjin。给定“保护自然”，测试能否召回 huan'jing（环境）。给定“国际”，测试能否召回 huang'jin（黄金）。再用“这家店可以以旧”测试是否保住 huan'jin（换金）。先用完整目标拼音确认词典和分词可达，分别测整词和分词拼接。额外加入 huanjing、huangjin 的正确输入，以及用户还没打完最后一个 g 的前缀。禁用和启用前后鼻音模糊音各测一遍，记录实际来源。

关键区别在于，已发生的点击很准，仍然可能少点一次。末尾补字母还可能属于补全。分别记录补全、模糊音、纠错和普通解码，防止同一结果被重复计功。此例是探针，尚未证明当前版本输出错误。

## 本地链路和可观测点

| 阶段 | 文件与行号 | 观察重点 |
|---|---|---|
| 触摸 | KeyboardSpatialModel.kt 141、299–450，BaseKeyboard.kt 237–260 | 按键几何、高斯前四、归一化位置、间隔、重叠、停留、面积、移动。热区调整可修改发出的字母。分别留存原命中键、实际发出键和触点，避免把热区改变误记为用户意图 |
| 桥接 | CommonKeyActionListener.kt 111，Fcitx.kt 113，native-lib.cpp 1233，chinese-addons 的 im/pinyin/pinyin.cpp 3891、4072 | 单次提示经 setNextTapHint 到 typeWithTapHint。检查插入、退格、部分上屏后的提示长度与位置 |
| 建图 | pinyinencoder.cpp 259、564，pinyincorrectionprofile.cpp 399–442 | 分音节图、边界补救和预建编辑表。有效两字母音节会跳过一类漏键映射。区分没有跨度、没有映射和有映射被过滤 |
| 音节与词典 | pinyindictionary.cpp 1310–1508、917–985，pinyinpersonalprofile.cpp 2433–2510 | 有坐标时原生层可重新计算附近键。合法且居中的音节过滤多类编辑，单边纠错上限按居中、其他合法、其余分为 2、6、10。智能模式每词最多 2 个纠错步骤，每步保留精确位置及最多 10 个纠错位置。步骤数并不等于字符编辑距离 |
| 句子 | core/decoder.cpp 147–246、540，pinyincontext.cpp 1657–2150、2445–2614 | 词图分桶、前向搜索、N-best，另有换位、删除和条件性替换补救。记录主路径丢失和旁路救回。精确保护会改变顺序，单音节另加 0.55 的优势要求，强个人偏好有例外 |
| 展示 | androidfrontend.cpp 156–322，Fcitx.kt 707–730，RerankFusionEngine.kt 217、736，ContextReplay.kt 75–100 | 前端至多取 24 项，默认至多 20 项竞争，另受固定项、跨度等条件约束。ONNX 关闭或未就绪仍可运行融合。记录入池、融合前后和保护后名次，另记生成候选。两层保护不能直接当作两个阈值相加 |
| 反馈 | pinyincontext.cpp 2992–3151、3298，pinyinpersonalprofile.cpp 2114，pinyin.cpp 2714、2853 | 展示顺序快照、选词、触摸对齐、退格关联、提交撤销。核对撤销前后各记忆版本，尤其区分默认上屏和明确改选 |

## 可借鉴的实现

核对 pboard 固定提交 512ae9d。其 [SpatialModel](https://github.com/Ahmad-A0/pboard/blob/512ae9d862b004b27dfea74f9a63a1298cd3f082/engine/src/main/kotlin/dev/pboard/engine/decode/SpatialModel.kt) 计算逐键相对代价。[TapDecoder](https://github.com/Ahmad-A0/pboard/blob/512ae9d862b004b27dfea74f9a63a1298cd3f082/engine/src/main/kotlin/dev/pboard/engine/decode/TapDecoder.kt) 复用公共触摸前缀，按 Trie 节点近似合并，以可达词的先验辅助剪枝，单独评估原拼写。[AutocorrectPolicy](https://github.com/Ahmad-A0/pboard/blob/512ae9d862b004b27dfea74f9a63a1298cd3f082/engine/src/main/kotlin/dev/pboard/engine/decode/AutocorrectPolicy.kt) 再按原词状态、长度和通道代价决定替换。[回放说明](https://github.com/Ahmad-A0/pboard/blob/512ae9d862b004b27dfea74f9a63a1298cd3f082/docs/bench/gboard-baseline.md) 的分人重置、几何复核和时序校验值得复用。

中文要保护的是覆盖相同输入跨度的可用精确解释。若剪枝损失集中在词典阶段，试验在相同预算内用可达词先验挑选保留路径，最终语言模型不再额外叠加这份先验。保留不同编辑余量和语言历史的状态，避免仅按 Trie 节点合并。先测增量解码与清空缓存重算的一致性。

## 实验顺序

1. 从 libime/test/testpinyinime_unit.cpp 的 testSmartLatticeAndSpatialSuite 扩展逐键回放。现有 PhraseReplay.kt 使用预设候选，可验证融合，无法测建图召回。原生回放固定词典、模糊音、用户快照和随机种子，Android 回放另验证原始 MotionEvent、多指次序、热区、重排与首屏耗时。
2. 每条记录包含样本、前缀、目标汉字及可接受拼音、上下文、触点、原始键与发出键。按目标跨度及路径记录首次丢失位置、原因、入池名次、各分项、策略前后首选、最终提交及耗时。若另一条路径仍能给出目标，计为路径损失，保留最终命中。
3. 基线冻结学习。分别只改一个变量做离线对照。A 保持现状。B 对合法居中且长度至少 3 的音节，额外留一个有词典延续支持的漏键位置，保留精确项和原首选门槛。检查后续代价过滤是否再次挡住该边。C 仅放宽词典纠错位置预算。D 固定候选和分数，分别回放两层保护开关的四种组合，原生层改变入池名单时另做端到端对照。E 保持同一批触点，交叉开关热区调整与原生个性化，检验两者是否相互放大。
4. 先按阶段损失决定后续方向。缺边多就修建图，词典剪枝多就试前瞻，候选在原生列表但进不了竞争池就试按来源保留少量名额。入池后才落败则逐项关闭个人、直抄、语义、在线排序，比较同样本的净救回和误伤。单独记录纯原生、零模型融合和已预热 ONNX。
5. 合成集覆盖合法变合法、非法拼音、跨界换位、重复、漏键、两处错误、简混拼、人名和正确输入。真人用知情同意的指定短句，分慢打和双指快打，按人留出测试，按时间划分历史与未来。敏感字段不采集。合成与真人分开报告，个人试用只能证明对该人的效果。
6. 报告错误样本目标入池率、Top1/3、原本正确却被改错的比例、每百字退格和选词次数、同一前缀异步换首次数、按键到首屏 P50/P95/P99。自动回放只测可观测指标，退格和选词负担需要真人任务。按人配对估计置信区间。预先约定误改与延迟容忍度，样本不足时保留实验开关。

## 冻结模型与个人记忆

建议以只读快照作为接口。下列为拟议契约，部分统计量需新增或从现有数据派生。

~~~text
snapshot(layout, posture, session, version)
  keys[26] = offset, covariance, effectiveCount, confidence
  edits = confusionCounts, opportunities, skip, repeat, swap, missing
  session = recentDrift, intervalStats, overlapRate, validMask
score(taps, snapshot) -> keyResidual[26], editResiduals, gapResiduals
feedback(commitId, alignment, source, confidence) / undo(commitId)
~~~

先复用个人高斯和纠错统计。样本少时回退群体先验，会话漂移单独衰减。按布局、姿势和版本缓存，撤销使快照失效。人名、短语和应用语言偏好留在词典及排序层。显式改选和明确目标优先，默认接受作弱反馈，歧义对齐不更新键中心。

先测固定高斯、现有个人高斯、无记忆小模型、带记忆小模型和打乱用户记忆五组。用局部时序网络加 FiLM，输出相对现有代价的残差，校准单位后每次编辑只计一次。漏键在触点间隙及首尾打分，重复与普通多打互斥。训练先用已知对齐的合成数据，再用真人指定拼音校准。历史只取当前样本之前，先预测再更新。比较冷启动、积累后和姿势切换后的表现。

若真实记忆组无法稳定超过无记忆与打乱记忆组，暂停扩大模型。若目标在进入打分前就被硬过滤，优先改变搜索可达性。若主要问题是同音词，优先改语言排序。
