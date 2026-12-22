// SPDX-License-Identifier: LGPL-2.1-or-later
// Standalone host microbenchmark. Link only pinyinhabits.cpp and cutf8.cpp.
#include <libime/pinyin/pinyinhabits.h>
#include <libime/pinyin/pinyinadaptiveorder_p.h>
#include <stdexcept>
#include <algorithm>
#include <chrono>
#include <cstddef>
#include <cstdlib>
#include <iostream>
#include <new>

// Single threaded. Count live requested bytes, excluding malloc overhead.
struct alignas(std::max_align_t) Header { size_t bytes; };
static size_t live, peak;
void *operator new(size_t n) {
    if (n > SIZE_MAX - sizeof(Header)) throw std::bad_alloc();
    auto p = static_cast<Header *>(std::malloc(sizeof(Header) + n));
    if (!p) throw std::bad_alloc();
    p->bytes = n;
    live += n;
    peak = std::max(peak, live);
    return p + 1;
}
void operator delete(void *ptr) noexcept {
    if (!ptr) return;
    auto p = static_cast<Header *>(ptr) - 1;
    live -= p->bytes;
    std::free(p);
}
void operator delete(void *ptr, size_t) noexcept { ::operator delete(ptr); }

using Memory = libime::PinyinHabitMemory;
using Clock = std::chrono::steady_clock;
template<typename F>
void measure(const char *label, int n, F run) {
    std::vector<long long> samples(n);
    auto base = peak = live;
    size_t checksum = 0;
    for (auto &s : samples) {
        const auto start = Clock::now();
        checksum += run();
        s = std::chrono::duration_cast<std::chrono::nanoseconds>(
            Clock::now() - start).count();
    }
    auto extra = peak - base;
    std::sort(samples.begin(), samples.end());
    std::cout << label << " ns p50=" << samples[n/2] << " p95="
              << samples[n*95/100] << " peak_extra=" << extra
              << " checksum=" << checksum << '\n';
}

// Stress the incremental model only, independently of existing habit and
// semantic caches. Preallocate the test input and timing samples separately.
static void measureOrders() {
    using libime::detail::AdaptiveOrder;
    Memory::Context ctx{"org.order", 2, 1800000000, 20833, {}};
    std::vector<Memory::Suggestion> picks(6);
    for (int i = 0; i < 6; ++i) picks[i].word = "选项" + std::string(1, 'a' + i);
    const auto base = peak = live;
    AdaptiveOrder model;
    auto say = [&](const std::string &w) {
        model.observe(ctx, ctx.penultimate + ctx.previous, w, false);
        ctx.penultimate = ctx.previous;
        ctx.previous = w;
    };
    for (int i = 0; i < 100000; ++i) {
        unsigned cp = 0x4e00 + i % 20000;
        std::string w = "词";
        w += char(0xe0 | (cp >> 12));
        w += char(0x80 | ((cp >> 6) & 63));
        w += char(0x80 | (cp & 63));
        say(w);
    }
    const size_t used = live - base + sizeof(model);
    const size_t high = peak - base + sizeof(model);
    std::cout << "adaptive bytes=" << used << " peak=" << high
              << " bound=" << model.capacityBytes() << '\n';
    if (model.bytes() != model.capacityBytes() || used != model.bytes() ||
        high > 5000000) throw std::runtime_error("order capacity");
    for (int i = 0; i < 6; ++i) {
        model.reset();
        for (auto w : {"周一", "下午", "我们", "一起", "去", "开会"}) say(w);
    }
    model.reset();
    for (auto w : {"周一", "下午", "我们", "一起", "去"}) say(w);
    picks[0].word = "开会";
    measure("full-order-query6", 15000, [&] {
        model.rerank(ctx, "一起去", 1.f, picks);
        return picks[0].order;
    });
    if (picks[0].order != 6) throw std::runtime_error("no sixth order");
    measure("full-order-update+undo", 15000, [&] {
        model.observe(ctx, "一起去", "开会", false);
        model.undo(false);
        return model.bytes();
    });
    model.clear();
    if (live != base) throw std::runtime_error("order memory retained");
}

int main() {
    measureOrders();
    Memory::Context ctx{"org.test.0", 2, 1800000000, 20833, {}};
    auto base = live;
    Memory m;
    auto teach = [&](std::string_view word, std::string_view py,
                     std::string_view before = {}) {
        m.breakSequence();
        return m.commit(ctx, before, word, py, {}, {});
    };
    for (int i = 31; i >= 0; --i) {
        ctx.app = "org.test." + std::to_string(i);
        m.setPeer(ctx.app, true);
        for (int j = 0; j < 64; ++j) {
            // Identical first eight terms. The rest are app-specific.
            const auto ch = char32_t(0x4e00 + j + (j < 8 ? 0 : i * 64));
            std::string word = "词";
            word += char(0xe0 | (ch >> 12));
            word += char(0x80 | ((ch >> 6) & 63));
            word += char(0x80 | (ch & 63));
            for (int k = 0; k < 2; ++k) teach(word, "ci'yu");
        }
        if (i) {
            for (int k = 0; k < 6; ++k) teach("项目", "xiang'mu", "确认");
        } else {
            teach("姓名", "xing'ming", "确认");
            teach("项目", "xiang'mu", "确认");
        }
    }
    auto query = [&] {
        auto v = m.complete(ctx, "确认", "xm");
        return v.size() + (!v.empty() && v.front().word == "项目");
    };
    auto initial = query();
    auto retained = live - base;
    std::cout << "records=" << m.size() << " retained=" << retained
              << " initial=" << initial << '\n';
    measure("reset+tie", 300, [&] {
        m.setPeer(ctx.app, true);
        return query();
    });
    measure("tie", 15000, query);
    measure("local", 15000, [&] { return m.complete(ctx, "", "cy").size(); });
    measure("commit", 3000, [&] { return teach("部署", "bu'shu"); });
    measure("commit+tie", 3000, [&] {
        teach("版本", "ban'ben");
        return query();
    });
}
