// SPDX-License-Identifier: GPL-3.0-or-later
// ARMSX1's side of the stand-ins in shim/: the settings object and the plain-Vulkan allocator.
#include "Config.h"
#include "vk_mem_alloc.h"

LsfgConfig GSConfig;
namespace EmuFolders { std::string Cache; }

namespace {
bool memoryType(VmaAllocator a, uint32_t bits, VkMemoryPropertyFlags flags, uint32_t* out) {
    VkPhysicalDeviceMemoryProperties p{};
    vkGetPhysicalDeviceMemoryProperties(a->physical, &p);
    for (uint32_t i = 0; i < p.memoryTypeCount; i++)
        if ((bits & (1u << i)) && (p.memoryTypes[i].propertyFlags & flags) == flags) { *out = i; return true; }
    return false;
}
}

VkResult vmaCreateImage(VmaAllocator a, const VkImageCreateInfo* info, const VmaAllocationCreateInfo*, VkImage* image, VmaAllocation* allocation, VmaAllocationInfo*) {
    VkResult r = vkCreateImage(a->device, info, nullptr, image);
    if (r != VK_SUCCESS) return r;
    VkMemoryRequirements need{};
    vkGetImageMemoryRequirements(a->device, *image, &need);
    VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    alloc.allocationSize = need.size;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    r = memoryType(a, need.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, &alloc.memoryTypeIndex)
        ? vkAllocateMemory(a->device, &alloc, nullptr, &memory) : VK_ERROR_OUT_OF_DEVICE_MEMORY;
    if (r == VK_SUCCESS) r = vkBindImageMemory(a->device, *image, memory, 0);
    if (r != VK_SUCCESS) {
        if (memory) vkFreeMemory(a->device, memory, nullptr);
        vkDestroyImage(a->device, *image, nullptr); *image = VK_NULL_HANDLE; return r;
    }
    *allocation = new VmaAllocation_T{memory, nullptr};
    return VK_SUCCESS;
}

void vmaDestroyImage(VmaAllocator a, VkImage image, VmaAllocation allocation) {
    if (image) vkDestroyImage(a->device, image, nullptr);
    if (allocation) { vkFreeMemory(a->device, allocation->memory, nullptr); delete allocation; }
}

VkResult vmaCreateBuffer(VmaAllocator a, const VkBufferCreateInfo* info, const VmaAllocationCreateInfo*, VkBuffer* buffer, VmaAllocation* allocation, VmaAllocationInfo* out) {
    VkResult r = vkCreateBuffer(a->device, info, nullptr, buffer);
    if (r != VK_SUCCESS) return r;
    VkMemoryRequirements need{};
    vkGetBufferMemoryRequirements(a->device, *buffer, &need);
    VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    alloc.allocationSize = need.size;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    void* mapped = nullptr;
    // Coherent, so a CPU write needs no flush (vmaFlushAllocation is a no-op here).
    r = memoryType(a, need.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, &alloc.memoryTypeIndex)
        ? vkAllocateMemory(a->device, &alloc, nullptr, &memory) : VK_ERROR_OUT_OF_DEVICE_MEMORY;
    if (r == VK_SUCCESS) r = vkBindBufferMemory(a->device, *buffer, memory, 0);
    if (r == VK_SUCCESS) r = vkMapMemory(a->device, memory, 0, VK_WHOLE_SIZE, 0, &mapped);
    if (r != VK_SUCCESS) {
        if (memory) vkFreeMemory(a->device, memory, nullptr);
        vkDestroyBuffer(a->device, *buffer, nullptr); *buffer = VK_NULL_HANDLE; return r;
    }
    *allocation = new VmaAllocation_T{memory, mapped};
    if (out) out->pMappedData = mapped;
    return VK_SUCCESS;
}

void vmaDestroyBuffer(VmaAllocator a, VkBuffer buffer, VmaAllocation allocation) {
    if (buffer) vkDestroyBuffer(a->device, buffer, nullptr);
    if (allocation) { vkFreeMemory(a->device, allocation->memory, nullptr); delete allocation; }
}

void vmaFlushAllocation(VmaAllocator, VmaAllocation, VkDeviceSize, VkDeviceSize) {}
