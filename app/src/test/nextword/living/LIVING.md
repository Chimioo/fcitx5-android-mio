# Mio Living v2: 端侧活体个性化下一词预测与拼音补全

本文档汇总 **Stage 6 (Living v2)** 的架构设计、训练与评测结果、生产接入状态，以及在其他设备上继续分析/复现的方法。

---

## 1. 核心架构（L0 + L1 + L2 + L3a）

与旧版冻结式统计模型不同，Living v2 采用 **「冻结小底座 + 端侧三层实时活体学习」**，全部在设备本地以纯 C++20 运行（零第三方推理框架、零骨干网反向传播）：

| 层级 | 模块 | 大小 | 学习方式 | 作用 |
|---|---|---|---|---|
| **L0** | 4 层 Causal Nano-Transformer（`d_emb=128`, `d_model=192`, `n_heads=4`, SwiGLU `ffn=384`, RoPE, RMSNorm；词+字组合绑定嵌入 `V=26,242`, `C=3,804`, `5,397,570` 参数） | **5.37 MiB** (INT8)；打包完整资产 `mio_living.bin` **5.82 MiB** | 离线仅在 LCCC `wide-tokens.bin`（147.8M tokens）训练，零 `home.tsv` / dev / test 泄漏 | 提供通用中文语境理解、零样本泛化、长距离语义表示 `q_t`（带 KV-Cache） |
| **L1** | 1～3 阶精确个人连续记忆（含 UTF-8 OOV 词与拼音） | 数十 KB | 实时更新，带独立分句确认、Dirichlet 先验 `(18.0, 8.1, 4.5)`、最小命中门控 `(2, 2, 1)`，支持撤回/忘词 | 精准记住用户固定口头禅、人名/地名/项目代号等 OOV 词组 |
| **L2** | 惊奇门控（Surprise-Gated）INT8 情景向量缓存 | ~100 KB | 当 L0 预测概率 `p0 < 0.35` 或目标为 OOV 时写入 `(q_hat_i8, word, pinyin)`，支持撤回/忘词 | 跨句语义类比泛化（例如新词「星港」仅在「测试」后教过，在未见过的相似语境下也能联想/补全） |
| **L3a** | 冷启动门控低秩语义残差适配器（`rank=16`, `Δq = g(N) * clamp(B(A h) + d, 0.65)` + 稀疏词偏置 `b_user`） | ~45–174 KB / scope | 每次上屏对 Top-K softmax 闭式在线梯度更新（~0.001 ms），带冷启动门控 `g(N)=N/(N+2000)`、正向偏置确认门控 `c/(c+2)` 与锚定衰减 `0.9985` | 让整个词表分布向当前用户/当前 App 的说话风格连续漂移；离线评测优于 rank-8 Transformer LoRA（L3b） |

### 关键防污染与隐私护栏
- **App 隔离**：按 `scopeId` 独立维护 L1/L2/L3a 状态（微信、代码编辑器等互不串味）。
- **严格防回声（Anti-Echo）**：抑制近期刚出现词的误重复。
- **不自喂反馈环**：点选预测候选（`isPredictionPick=true`）时不更新 L2/L3a 神经权重，防止模型自我放大幻觉。
- **可撤回 / 可遗忘**：支持 `undoLastCommit()`、`forgetWord()`、`clearAppProfile()` 与二进制持久化 `pinyin/user.living`。

---

## 2. 实测成绩汇总（全部来自保存的 JSON 实跑结果）

### 2.1 L0 底座量化无损性（`train_summary.json`）
- FP32 dev: `CE = 4.8152`, `top1 = 16.79%`, `top3 = 27.55%`
- INT8 dev: `CE = 4.8147`, `top1 = 16.74%`, `top3 = 27.59%`（5.37 MiB，零精度损失）

### 2.2 通用自然对白 210,983 边界（`benchmark_results.json` / `verify_v2.py`）
- `memory` (6 MiB): exact `45,001 (21.33%)`, multi `3,989`, wrongRepeat `3,135`
- `wide_ens` (43 MiB): exact `50,606 (23.99%)`, multi `6,347`, wrongRepeat `3,082`
- **`L0` 冻结底座 (5.37 MiB)**:
  - 无严格防回声 (`benchmark_results.json`): exact `53,188 (25.21%)`, top1 `33,245`, multi `7,616`
  - 开启 v2 严格防回声 (`verify_v2.py`): exact `52,670 (24.96%)`, multi `7,598`, wrongRepeat `1,158`（比 `wide_ens` 降 62%）
- **完全未见多字搭配（7,240 位置，`wide_novel` 口径）**：`wide_ens = 0`，`memory = 4`，**`L0 = 34`（top1 = 15）**
- **长距离前置宾语探针（`topics-test.txt`，2,981 题，零硬编码 jieba 规则）**：模板 0/1/2 命中 `204 (top1=128)` / `185 (top1=105)` / `131 (top1=71)`

### 2.3 5 说话人个性化 `home test`（42,834 边界，`v2_verify_results.json`）

| 方案 | exact Top-3 | Top-1 | multi | wrongRep | surp_hit (34,969) |
|---|---|---|---|---|---|
| `memory` (6 MiB) | `8,622 (20.13%)` | `5,074` | `799` | `614` | `3,137` |
| `wide_ens` (43 MiB) | `9,006 (21.03%)` | `5,219` | `952` | `602` | `3,022` |
| v2 `L0` 冻结 | `8,376 (19.55%)` | `5,021` | `946` | `171` | `1,488` |
| v2 `L0+L2` (fit) | `8,758 (20.45%)` | `5,215` | `1,038` | `164` | `1,889` |
| v2 `L0+L3a` (fit) | `9,119 (21.29%)` | `5,434` | `1,138` | `167` | `2,611` |
| v2 `L0+L1` (fit) | `9,155 (21.37%)` | `5,537` | `1,067` | `146` | `2,417` |
| **v2 `L0+L1+L2+L3a` (fit, OWN)** | **`9,490 (22.16%)`** | `5,783` | `1,227` | `123` | `3,213` |
| v2 `L0+L1+L2+L3a` (SWAPPED 对照) | `8,445 (19.72%)` | `5,001` | `961` | `129` | `2,320` |
| **v2 `L0+L1+L2+L3a` (OWN, ONLINE)** | **`10,262 (23.96%)`** | **`6,295 (14.70%)`** | **`1,475`** | **`139`** | **`3,950`** |

- **冷启动学习曲线（`v2_verify_results.json`）**：全程严格正收益，从第 1 句起即高于 L0：
  - `0–200` 句：`726 → 768`（`+1.14%`）
  - `200–500` 句：`1,140 → 1,169`（`+0.58%`）
  - `500–1500` 句：`3,702 → 4,069`（`+2.11%`）
  - `1500–3000` 句：`6,052 → 6,843`（`+2.83%`）
  - `3000–6000` 句：`9,767 → 11,496`（`+3.96%`）
  - `6000+` 句：`11,157 → 13,921`（`+5.35%`）
- **1～3 键拼音前缀补全（复用 KV-Cache，`benchmark_results.json`）**：
  - 1 键命中 `68,472 / 146,660 (46.69%)`；2 键 `86,720 / 146,659 (59.13%)`（多字 `47.56%`）；3 键 `67,100 / 98,734 (67.96%)`
  - 净节省按键：`277,067`（vs 旧版 `245,440`，`+31,627`）

---

## 3. 当前生产接入状态（便于继续分析与扩展）

生产代码快照位于 `prod_living_integration/`（对应主仓路径）：

1. **已接入**：
   - 无拼音下一词联想：`pinyinprediction.cpp`（移除旧版 128d 幻觉段，融合 `PinyinLivingModel::predictNext()`）
   - 1～3 键拼音前缀直出补全：`pinyin.cpp` 的 `recallHabits()` → `profile.living().completePrefix(...)`
   - 实时观测、撤回、忘词、App 隔离、异步加载 `mio_living.bin`、持久化 `pinyin/user.living`：`pinyinliving.h/.cpp`、`pinyinpersonalprofile.h/.cpp`、`pinyin.cpp`
   - 设置页开关与状态：`learning-ui/.../LearningDashboardModel.kt`、`HabitOverview.kt`、`LearningDashboardScreen.kt`
2. **尚未接入（后续可继续分析/扩展的重点）**：
   - **常规拼音解码候选词的重排**（`pinyincontext.cpp` 中 4+ 字母全拼、同音词消歧、双拼、句中部分选词后的候选排序）：目前仍由 KenLM + `PinyinPersonalProfile` + `UserTwin` + `HabitMemory::scoreCandidatesBatch` 完成，尚未调用 `PinyinLivingModel` 批量打分。

---

## 4. 目录结构与跨设备复现命令

```text
├── LIVING.md                                   # 本文档
├── README.md / verification.txt                # 旧版 Stage 1–5 汇总与验证记录
├── app/src/test/nextword/                      # Stage 1–5 全部文档与脚本
│   └── living/                                 # Stage 6 Living v2 全部源码
│       ├── model.py                            # L0 Nano-Transformer + INT8 导出
│       ├── train_backbone.py                   # L0 训练脚本（需 wide-tokens.bin）
│       ├── living_engine.py                    # L1/L2/L3a + L3b(LoRA) 参考实现
│       ├── data_utils.py                       # 语料与评测集加载
│       ├── tune_dev.py / tune_v2_dev.py        # 严格在 home dev 上的联合调参
│       ├── benchmark.py                        # 完整基准（Suite A/B/C + LoRA 对比）
│       ├── verify_v2.py                        # Living v2 消融、冷启动、OOV/撤回/忘词验证
│       ├── personal_probe.py                   # 说话人风格与 OOV 定性探针
│       ├── pack_asset.py                       # 打包单文件 mio_living.bin
│       ├── living_bench.cpp                    # 独立 C++20 INT8 引擎与延迟基准
│       ├── test_prod_living.cpp                # 生产 pinyinliving.cpp 集成单元测试
│       └── requirements-living.txt             # Python 依赖（PyTorch + NumPy）
├── build/nextword-living/                      # L0 权重与全套实验结果 JSON
│   ├── nano_backbone.pt                        # FP32 checkpoint (24 MB)
│   ├── nano_backbone_int8.bin                  # 导出 INT8 权重 (5.6 MB)
│   ├── train_summary.json                      # 训练曲线与量化对比
│   ├── dev_tuned_cfg.json / v2_dev_cfg.json    # dev 调优超参
│   ├── benchmark_results.json                  # 全量 Suite A/B/C 结果
│   └── v2_verify_results.json                  # v2 最终验证与冷启动曲线
├── build/nextword-lab/                         # 评测集、词表与基线对齐输出（不含大体积原始训练包）
├── app/src/main/assets/usr/share/libime/
│   └── mio_living.bin                          # 生产打包单文件资产 (5.82 MiB)
└── prod_living_integration/                    # 生产端 C++ / Kotlin 接入源码快照
```

### 在另一台设备安装环境并运行分析
```bash
python -m venv .venv
# Windows: .venv\Scripts\activate   |   Linux/macOS: source .venv/bin/activate
pip install -r app/src/test/nextword/living/requirements-living.txt

# 1. 复现 Living v2 完整验证（消融、OWN vs SWAPPED、冷启动曲线、OOV/撤回/忘词）
python app/src/test/nextword/living/verify_v2.py build/nextword-lab build/nextword-living

# 2. 在 home dev 上重新探索/调参
python app/src/test/nextword/living/tune_v2_dev.py build/nextword-lab build/nextword-living

# 3. 定性探针（对比不同用户与 OOV 泛化）
python app/src/test/nextword/living/personal_probe.py build/nextword-lab build/nextword-living

# 4. 重新打包 mio_living.bin
python app/src/test/nextword/living/pack_asset.py build/nextword-lab build/nextword-living app/src/main/assets/usr/share/libime/mio_living.bin

# 5. 编译并运行纯 C++20 INT8 推理基准（任意带 g++/clang++ 的平台）
g++ -O3 -std=c++20 app/src/test/nextword/living/living_bench.cpp -o living_bench -lm
./living_bench build/nextword-living/nano_backbone_int8.bin
```

> **说明**：便携 zip 包省略了 Windows `venv/`（4.29 GB）以及仅在“从头重训 L0 / 重算 `wide_novel` 词对表”时才需要的原始大语料（`wide-tokens.bin` 282 MB、`lccc-train.gz` 353 MB、`fit.raw` 812 MB 等；这些原始文件仍完整保留在本机 `Mio-NextWord/build/nextword-lab/` 中）。所有推理、调参、个性化验证、探针和 C++ 基准均可在任意设备上直接从 zip 解压运行。
