# “的”后预测和个人检索实验

用 [CRECIL](https://github.com/bistu-nlp-lab/CRECIL) 的 My_home 五位角色对白模拟不同用户。第 1–65 集建立历史，66–85 集选取检索权重，86–120 集评估。测试集共 42,834 个非句末边界，其中 1,143 个前词为“的”。长前文子集有 417 个，前文含“的”至少 6 词。这里只测同一分句内的信息，无法据此推算跨句、长文或真实用户的效果。

## 前文有没有用

冻结 Living 并关闭在线学习。下表为前三候选中包含下一个原分词的次数。比较用同一模型改变可见前文长度，避免把分词差异当成语义能力差异。

| 模型与范围 | 只看“的” | 最近五词 | 整个分句前缀 |
|---|---:|---:|---:|
| Living 全部 | 72 | 178 | 191 |
| Living 长前文 | 23 | 60 | 73 |
| Qwen3-0.6B-Base 全部 | 0 | 105 | 136 |
| Qwen3-0.6B-Base 长前文 | 0 | 44 | 75 |

Living 的长前文中有 357 处前三内容或顺序随五词之前的内容改变。Qwen 从概率最高的 128 个 token 中取最靠前的三个纯汉字 token，可能只有半个词。长前文只要求首字相同，Living 命中 87 次，Qwen 命中 100 次。未做多 token 拼词或词典约束解码。例如“这台电脑的”对应 Living 的“人、问题、质量”和 Qwen 的“硬盘、主板、内存”。

反方向统计采用现有原生联排的冷启动回放，词典补尾按显示文本计。“的”排第一 2,448 次，实际下一词为“的”共 1,517 次，交集 618 次。说明值得校准高频虚词的分数，统一屏蔽也会损失正确结果。

## 用过去相似的前文找用户实际写过的词

参考 [kNN-LM](https://arxiv.org/abs/1911.00172) 的检索思路。按角色分开索引 2,421 个历史位置。键为截至“的”的前文向量，值为实际下一词。分别测试 Living 128 维伪量化向量和 Qwen 倒数第二层末位置的 1,024 维向量。减去拟合集均值并归一化，按余弦取最近 16 条，温度 0.09 进行 softmax 投票。原前三权重 1、0.65、0.45，叠加得票后重排。检索权重在开发集冻结 Living 的前三指标上选择，Living 取 1，Qwen 取 3。对照组按角色名排序，循环换用下一位角色的库。

| 原生联排 + 离线重排 | 前三 / 1,143 | 长前文前三 / 417 | 首选 / 1,143 | 换人后前三 / 1,143 |
|---|---:|---:|---:|---:|
| 冷启动 | 206 | 71 | 120 | — |
| 冷启动 + Living 检索 | 217 | 71 | 125 | 207 |
| 冷启动 + Qwen 检索 | 226 | 81 | 135 | 205 |
| 已预学习 | 176 | 61 | 112 | — |
| 已预学习 + Living 检索 | 184 | 65 | 117 | 176 |
| 已预学习 + Qwen 检索 | 184 | 65 | 119 | 179 |

预学习让全体 42,834 个位置的原生前三命中从 9,275 增至 9,701，但“的”后从 206 降至 176。两种检索都只挽回 8 次。应先测高频末词下各记忆层对通用分数的影响。可按相似前文的支持度和下一词分布的集中程度决定是否采用个人经验。这里没有证据证明扩大模型就能解决过度学习。

原生联排在测试集逐词学习，检索库固定。冷启动组只有检索库读过拟合集，预学习组也把同一人的拟合集全部喂给 Living 和 Habits。候选按显示文本比较，实验只做离线重排，未模拟点选、撤销或候选变化对后续输入的影响。角色、主题和个人习惯在这份语料里有混杂。脚本只在主机内存中建立索引，未接入 Android，也未测手机延迟或耗电。

## 工程处理

连续输入时，Living 可以在会话和后缀匹配时从已提交词恢复更长前文。意图记忆按末词分桶，每桶 24 条，每条只保留末词之前的四个词位。实验性地用一个较远的低频词替换一个近词位，42,834 次回放前三净增为零，已撤回。

编辑器恢复路径最多检查最近 8 个汉字，分词结果还受语言模型阶数限制。本次保留恢复出的前缀，手输、点选后共同维护最多 24 词的分句缓存。未增加编辑器读取量。回放直接使用语料给出的前文，不能衡量这处修复的收益。

## 本机复现

没有 home.tsv 时，在仓库根目录运行 app/src/test/nextword/fixtures.ps1 获取公开语料，再用安装了 jieba 0.42.1 和 pypinyin 0.55.0 的 Python 执行 `python app/src/test/nextword/prepare.py build/nextword-lab`。语料和生成结果都留在 build 目录。

使用 MSYS2 UCRT64、已有的 Living Python 环境和本地模型，Qwen 实验使用支持 BF16 的 CUDA、Transformers 4.53.3。[官方权重](https://huggingface.co/Qwen/Qwen3-0.6B-Base) 放在 build/context-review/qwen3，另需 config.json、tokenizer.json、tokenizer_config.json。可跳过 Qwen，仅运行原生探针。

~~~powershell
./app/src/test/cpp/run_learning_audit.ps1 -ComposeReplay -SemanticDim 128
$env:Path = "C:/msys64/ucrt64/bin;$env:Path"
$env:PYTHONUTF8 = 1
$env:HF_HUB_OFFLINE = 1
$py = "build/nextword-living/venv/Scripts/python.exe"
$t = "app/src/test/nextword/living"
$homeTsv = "build/nextword-lab/home.tsv"
$probe = "build/learning-audit/living-context-128.exe"
$replay = "build/learning-audit/continuation-128.exe"
$d = "build/context-review"
$env:PYTHONPATH = "$d/deps"
& $py "$t/probe_de.py" $homeTsv $probe --teacher "$d/qwen3" --examples "$t/probe_de_examples.txt"
foreach ($mode in "zero", "warm-zero") {
    & $replay $homeTsv test "$d/$mode.tsv" "--$mode"
    foreach ($model in "build/nextword-living/nano_backbone.pt", "$d/qwen3") {
        & $py "$t/probe_de_memory.py" $homeTsv $probe $model --replay "$d/$mode.tsv"
    }
}
~~~
