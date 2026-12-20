// Every Vulkan function the engine calls, as a pointer filled from a Vulkan library opened at run
// time instead of a symbol linked from the system's libvulkan.so. That is what lets a replacement
// GPU driver be used (vk_dispatch.cpp): the same calls then reach whichever library was opened.
// Force-included into every source of the GPU library, ahead of any <vulkan/vulkan.h>.
#pragma once
#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES
#endif
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <vulkan/vulkan.h>

#define PSXVK_FUNCTIONS(X) \
    X(vkAcquireNextImageKHR) X(vkAllocateCommandBuffers) X(vkAllocateDescriptorSets) X(vkAllocateMemory) \
    X(vkBeginCommandBuffer) X(vkBindBufferMemory) X(vkBindImageMemory) X(vkCmdBeginRenderPass) \
    X(vkCmdBindDescriptorSets) X(vkCmdBindPipeline) X(vkCmdBlitImage) X(vkCmdClearColorImage) \
    X(vkCmdCopyBuffer) X(vkCmdCopyBufferToImage) X(vkCmdCopyImage) X(vkCmdCopyImageToBuffer) \
    X(vkCmdDispatch) X(vkCmdDraw) X(vkCmdEndRenderPass) X(vkCmdFillBuffer) \
    X(vkCmdPipelineBarrier) X(vkCmdPushConstants) X(vkCmdSetScissor) X(vkCreateAndroidSurfaceKHR) \
    X(vkCreateBuffer) X(vkCreateCommandPool) X(vkCreateComputePipelines) X(vkCreateDescriptorPool) \
    X(vkCreateDescriptorSetLayout) X(vkCreateDevice) X(vkCreateFence) X(vkCreateFramebuffer) \
    X(vkCreateGraphicsPipelines) X(vkCreateImage) X(vkCreateImageView) X(vkCreateInstance) \
    X(vkCreatePipelineLayout) X(vkCreateRenderPass) X(vkCreateSampler) X(vkCreateSemaphore) \
    X(vkCreateShaderModule) X(vkCreateSwapchainKHR) X(vkDestroyBuffer) X(vkDestroyCommandPool) \
    X(vkDestroyDescriptorPool) X(vkDestroyDescriptorSetLayout) X(vkDestroyDevice) X(vkDestroyFence) \
    X(vkDestroyFramebuffer) X(vkDestroyImage) X(vkDestroyImageView) X(vkDestroyInstance) \
    X(vkDestroyPipeline) X(vkDestroyPipelineLayout) X(vkDestroyRenderPass) X(vkDestroySampler) \
    X(vkDestroySemaphore) X(vkDestroyShaderModule) X(vkDestroySurfaceKHR) X(vkDestroySwapchainKHR) \
    X(vkDeviceWaitIdle) X(vkEndCommandBuffer) X(vkEnumerateDeviceExtensionProperties) X(vkEnumeratePhysicalDevices) \
    X(vkFreeDescriptorSets) X(vkFreeMemory) X(vkGetBufferMemoryRequirements) X(vkGetDeviceProcAddr) \
    X(vkGetDeviceQueue) X(vkGetImageMemoryRequirements) X(vkGetInstanceProcAddr) X(vkGetPhysicalDeviceFeatures2) \
    X(vkGetPhysicalDeviceFormatProperties) X(vkGetPhysicalDeviceMemoryProperties) X(vkGetPhysicalDeviceProperties) X(vkGetPhysicalDeviceQueueFamilyProperties) \
    X(vkGetPhysicalDeviceSurfaceCapabilitiesKHR) X(vkGetPhysicalDeviceSurfaceFormatsKHR) X(vkGetPhysicalDeviceSurfaceSupportKHR) X(vkGetSwapchainImagesKHR) \
    X(vkInvalidateMappedMemoryRanges) X(vkMapMemory) X(vkQueuePresentKHR) X(vkQueueSubmit) X(vkResetCommandBuffer) \
    X(vkResetFences) X(vkUnmapMemory) X(vkUpdateDescriptorSets) X(vkWaitForFences)

#define PSXVK_DECLARE(name) extern PFN_##name name;
PSXVK_FUNCTIONS(PSXVK_DECLARE)
#undef PSXVK_DECLARE

/**
 * The replacement driver to use from the next time Vulkan is opened: an adrenotools driver pack
 * unpacked in [directory] whose library is [library]. Empty strings go back to the system driver.
 * [redirect] is a writable folder for the driver's own files, [hooks] the app's native library
 * folder, where the loader's hook libraries are.
 */
void psxvk_set_driver(const char* directory, const char* library, const char* redirect, const char* hooks);
/** Opens Vulkan (the chosen driver, else the system's) and fills the pointers. Throws if neither opens. */
void psxvk_acquire();
/** Balances psxvk_acquire. The library stays open; a different driver is opened once nothing uses this one. */
void psxvk_release();
/** One line for the log and the driver screen: which library is in use, or why the chosen one is not. */
const char* psxvk_status();
