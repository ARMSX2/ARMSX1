// SPDX-License-Identifier: GPL-3.0-or-later
// What the ported frame generation code asks of PCSX2's Vulkan device, answered by ARMSX1's
// presenter: the device handles, three optional features, and a wait for submitted work.
#pragma once
#include <vulkan/vulkan.h>
class GSDeviceVK {
public:
    struct OptionalExtensions {
        bool vk_khr_vulkan_memory_model = false;
        bool vk_ext_robustness2_null_descriptor = false;
        bool vk_khr_shader_float16_int8 = false;
    };
    GSDeviceVK(VkPhysicalDevice physical_, VkDevice device_, OptionalExtensions extensions_)
        : physical(physical_), device(device_), extensions(extensions_) { instance = this; }
    ~GSDeviceVK() { if (instance == this) instance = nullptr; }
    VkDevice GetDevice() const { return device; }
    VkPhysicalDevice GetPhysicalDevice() const { return physical; }
    const OptionalExtensions& GetOptionalExtensions() const { return extensions; }
    void WaitForGPUIdle() const { vkDeviceWaitIdle(device); }
    static GSDeviceVK* GetInstance() { return instance; }
private:
    VkPhysicalDevice physical;
    VkDevice device;
    OptionalExtensions extensions;
    static inline GSDeviceVK* instance = nullptr;
};
