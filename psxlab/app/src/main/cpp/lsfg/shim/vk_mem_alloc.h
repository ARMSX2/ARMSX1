// SPDX-License-Identifier: GPL-3.0-or-later
// The five VMA calls the ported frame generation code makes, on plain Vulkan allocations: one
// allocation per image or buffer. There are a few dozen, made once when generation starts.
#pragma once
#include <vulkan/vulkan.h>
struct VmaAllocator_T { VkPhysicalDevice physical; VkDevice device; };
using VmaAllocator = VmaAllocator_T*;
struct VmaAllocation_T { VkDeviceMemory memory; void* mapped; };
using VmaAllocation = VmaAllocation_T*;
enum VmaMemoryUsage { VMA_MEMORY_USAGE_UNKNOWN = 0, VMA_MEMORY_USAGE_GPU_ONLY, VMA_MEMORY_USAGE_CPU_TO_GPU, VMA_MEMORY_USAGE_GPU_TO_CPU };
enum VmaAllocationCreateFlagBits { VMA_ALLOCATION_CREATE_MAPPED_BIT = 1, VMA_ALLOCATION_CREATE_WITHIN_BUDGET_BIT = 2 };
struct VmaAllocationCreateInfo { VkFlags flags; VmaMemoryUsage usage; VkMemoryPropertyFlags requiredFlags; };
struct VmaAllocationInfo { void* pMappedData; };
VkResult vmaCreateImage(VmaAllocator, const VkImageCreateInfo*, const VmaAllocationCreateInfo*, VkImage*, VmaAllocation*, VmaAllocationInfo*);
void vmaDestroyImage(VmaAllocator, VkImage, VmaAllocation);
VkResult vmaCreateBuffer(VmaAllocator, const VkBufferCreateInfo*, const VmaAllocationCreateInfo*, VkBuffer*, VmaAllocation*, VmaAllocationInfo*);
void vmaDestroyBuffer(VmaAllocator, VkBuffer, VmaAllocation);
void vmaFlushAllocation(VmaAllocator, VmaAllocation, VkDeviceSize, VkDeviceSize);
