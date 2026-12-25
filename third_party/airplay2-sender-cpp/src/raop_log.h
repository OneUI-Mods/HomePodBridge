// SPDX-License-Identifier: Apache-2.0
#pragma once
// ログの引数を順に {} へ埋め込む。二重の波括弧は文字として扱う。

#include <functional>
#include <charconv>
#include <cstdio>
#include <string>
#include <string_view>
#include <type_traits>

namespace fxchain {

enum class RaopLogLevel { Info, Warn };
using RaopLogSink = std::function<void(RaopLogLevel, const std::string&)>;

namespace raop_detail {

inline void appendArg(std::string& out, const std::string& v) { out += v; }
inline void appendArg(std::string& out, std::string_view v)   { out.append(v.data(), v.size()); }
inline void appendArg(std::string& out, const char* v)        { out += v ? v : "(null)"; }
inline void appendArg(std::string& out, bool v)               { out += v ? "true" : "false"; }
inline void appendArg(std::string& out, char v)               { out += v; }
template <class T> requires std::is_integral_v<T>
inline void appendArg(std::string& out, T value) {
    char buffer[32];
    const auto result = std::to_chars(buffer, buffer + sizeof(buffer), +value);
    if (result.ec == std::errc{}) out.append(buffer, result.ptr);
}

inline void appendArg(std::string& out, double value) {
    char buffer[48];
    const int size = std::snprintf(buffer, sizeof(buffer), "%.6g", value);
    if (size > 0 && static_cast<size_t>(size) < sizeof(buffer))
        out.append(buffer, static_cast<size_t>(size));
}

inline void formatInto(std::string& out, std::string_view fmt) {
    for (size_t i = 0; i < fmt.size(); ++i) {
        const char c = fmt[i];
        if ((c == '{' || c == '}') && i + 1 < fmt.size() && fmt[i + 1] == c) { out += c; ++i; }
        else out += c;
    }
}
template <class T, class... Rest>
inline void formatInto(std::string& out, std::string_view fmt,
                       const T& first, const Rest&... rest) {
    for (size_t i = 0; i < fmt.size(); ++i) {
        const char c = fmt[i];
        if (c == '{') {
            if (i + 1 < fmt.size() && fmt[i + 1] == '{') { out += '{'; ++i; continue; }
            const size_t close = fmt.find('}', i);
            if (close == std::string_view::npos) { out.append(fmt.substr(i)); return; }
            appendArg(out, first);
            formatInto(out, fmt.substr(close + 1), rest...);
            return;
        }
        if (c == '}' && i + 1 < fmt.size() && fmt[i + 1] == '}') { out += '}'; ++i; continue; }
        out += c;
    }
}

}

// 余分な引数は無視し、不足時は残りの文字列をそのまま保持する。
template <class... A>
inline std::string raopFormat(std::string_view fmt, const A&... a) {
    std::string out;
    out.reserve(fmt.size() + 16);
    raop_detail::formatInto(out, fmt, a...);
    return out;
}

}
