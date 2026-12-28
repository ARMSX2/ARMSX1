// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Save-state archive: each device lists its fields once in serialize(Archive&), which both writes and reads.
#pragma once
#include <array>
#include <cstdint>
#include <cstring>
#include <deque>
#include <optional>
#include <stdexcept>
#include <string>
#include <type_traits>
#include <vector>

namespace psxlab {

struct StateError:std::runtime_error {using std::runtime_error::runtime_error;};

template<bool Reading>
class Archive {
    std::vector<uint8_t>* out=nullptr;const uint8_t* in=nullptr;size_t size=0,at=0;
    void raw(void* data,size_t bytes){
        if constexpr(Reading){if(at+bytes>size)throw StateError("Save state is truncated");memcpy(data,in+at,bytes);at+=bytes;}
        else{const uint8_t* p=static_cast<const uint8_t*>(data);out->insert(out->end(),p,p+bytes);}
    }
    template<class T> void one(T& value){
        if constexpr(std::is_arithmetic_v<T>||std::is_enum_v<T>){raw(&value,sizeof value);}
        else if constexpr(requires{value.serialize(*this);}){value.serialize(*this);}
        else static_assert(sizeof(T)==0,"Type has no serialize()");
    }
    void one(bool& value){uint8_t b=value;raw(&b,1);value=b!=0;}
    void one(std::string& value){uint32_t n=uint32_t(value.size());raw(&n,4);if constexpr(Reading){value.resize(n);}if(n)raw(value.data(),n);}
    template<class T,size_t N> void one(std::array<T,N>& value){if constexpr(std::is_arithmetic_v<T>)raw(value.data(),sizeof(T)*N);else for(T& v:value)one(v);}
    template<class T> void one(std::vector<T>& value){
        uint32_t n=uint32_t(value.size());raw(&n,4);
        if constexpr(Reading){if(n>64*1024*1024)throw StateError("Save state is corrupt");value.resize(n);}
        if constexpr(std::is_arithmetic_v<T>&&!std::is_same_v<T,bool>){if(n)raw(value.data(),sizeof(T)*n);}
        else for(auto& v:value){T item=v;one(item);v=item;}
    }
    template<class T> void one(std::deque<T>& value){
        uint32_t n=uint32_t(value.size());raw(&n,4);
        if constexpr(Reading){if(n>1024*1024)throw StateError("Save state is corrupt");value.resize(n);}
        for(T& v:value)one(v);
    }
    template<class T> void one(std::optional<T>& value){
        bool present=value.has_value();one(present);
        if constexpr(Reading){if(present){if(!value)value.emplace();one(*value);}else value.reset();}
        else if(present)one(*value);
    }
public:
    static constexpr bool reading=Reading;
    explicit Archive(std::vector<uint8_t>& destination) requires(!Reading):out(&destination){}
    Archive(const uint8_t* data,size_t bytes) requires(Reading):in(data),size(bytes){}
    template<class... T> void operator()(T&... values){(one(values),...);}
    void bytes(void* data,size_t n){raw(data,n);}
    size_t position()const{return Reading?at:out->size();}
};
using StateWriter=Archive<false>;
using StateReader=Archive<true>;
}  // namespace psxlab
