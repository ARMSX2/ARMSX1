#include "display_layout.h"
#include "output_options.h"
#include "native_timing.h"
// Original Vulkan display backend, shared by native Vulkan and compatibility rendering.
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>
#include <android/native_window_jni.h>
#include <android/hardware_buffer.h>
#include <jni.h>
#include <vector>
#include <string>
#include <stdexcept>
#include <algorithm>
#include <cstring>
#include <unistd.h>
#include <memory>
#include <atomic>
#include "shader_chain.h"
#include "frame_generation_vk.h"
#include "frame_generation_log.h"
#include "prerotate_shaders.h"
#include "vulkan_gpu_android.h"
#include "stereo_vk.h"

namespace {
void checked(VkResult r,const char* operation){if(r!=VK_SUCCESS)throw std::runtime_error(std::string(operation)+" (Vulkan "+std::to_string(r)+")");}
class Output {
    // First member, so Vulkan is open before anything below is made and stays open until all of
    // it is gone, including when the constructor throws part-way.
    struct VulkanLibrary{VulkanLibrary(){psxvk_acquire();}~VulkanLibrary(){psxvk_release();}} vulkanLibrary;
    NativeTiming timing;
    VkInstance instance=VK_NULL_HANDLE;VkPhysicalDevice physical=VK_NULL_HANDLE;VkDevice device=VK_NULL_HANDLE;VkQueue queue=VK_NULL_HANDLE;uint32_t family=0;
    VkSurfaceKHR surface=VK_NULL_HANDLE;ANativeWindow* window=nullptr;VkSwapchainKHR chain=VK_NULL_HANDLE;VkExtent2D extent{};VkSurfaceCapabilitiesKHR chainCapabilities{};std::vector<VkImage> images;std::vector<VkSemaphore> hdFinished;
    VkCommandPool pool=VK_NULL_HANDLE;VkCommandBuffer command=VK_NULL_HANDLE;VkFence fence=VK_NULL_HANDLE;VkSemaphore acquired=VK_NULL_HANDLE,rendered=VK_NULL_HANDLE;
    VkBuffer staging=VK_NULL_HANDLE;VkDeviceMemory stagingMemory=VK_NULL_HANDLE;void* mapped=nullptr;const int maxPixels;VkDeviceSize stagingCapacity=0;
    std::atomic<uint64_t> stagingBytes{0},stagingAllocated{0},stagingAllocations{0};
    VkImage source=VK_NULL_HANDLE;VkDeviceMemory sourceMemory=VK_NULL_HANDLE;int sourceW=0,sourceH=0;bool sourceReady=false,linear=true;
    bool orderedColor=false;bool sharedSupported=false,sharedAsync=false;VkSemaphore producerReady=VK_NULL_HANDLE;PFN_vkImportSemaphoreFdKHR importReadyFd=nullptr;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID getHardwareProperties=nullptr;
    struct SharedAllocation{AHardwareBuffer* buffer;VkImage image;VkDeviceMemory memory;};std::vector<SharedAllocation> sharedAllocations;AHardwareBuffer* sharedBuffer=nullptr;VkImage sharedImage=VK_NULL_HANDLE;VkDeviceMemory sharedMemory=VK_NULL_HANDLE;
    jlong previousJavaToken=0;int previousJavaWindowW=0,previousJavaWindowH=0;bool previousJavaFilter=false;
    bool shadersTouched=false,lastInputShared=false,lastInputValid=false,lastDisplayedShader=false,displayedBlack=false;int lastW=0,lastH=0,nativeW=0,nativeH=0;
    VkImage directImage=VK_NULL_HANDLE;
    // Frame generation (frame_generation_vk.h). requestCapture() turns the next present call into a copy of
    // its input into the history; presentFrameGen() then shows generated or newest pictures in order.
    psxfg::VkFrameGen frameGen;psxfg::FrameGenLog fgLog;int captureMode=0;bool captureFailed=false,captureReset=false,frameGenShown=false,frameGenFilter=false;std::atomic<uint64_t> generatedFrames{0};std::string frameGenError;
    psxstereo::VkStereo stereo;bool stereoFailed=false,stereoShown=false;
    double outputAspect=4.0/3.0;bool outputStretch=false,outputInteger=false;PsxDisplayWindow outputWindow;
    std::atomic<uint64_t> presented{0},reused{0},javaUploadBytes{0},chainBuilds{0},suboptimalPresents{0},outdatedPresents{0};
    // Pre-rotation. A landscape game on a portrait-native panel reports a rotated currentTransform.
    // Presenting identity content then makes the compositor rotate every frame (and returns
    // VK_SUBOPTIMAL_KHR each time). Instead the picture is drawn upright into `upright` and turned
    // into the panel-oriented swapchain image by one fullscreen draw.
    // The user's own rotation adds to the panel's: `extent` is then the size of the picture before turning.
    uint32_t quarterTurns=0;bool rotationFailed=false;VkExtent2D chainExtent{},windowExtent{};
    PsxOutputOptions options;
    /** Rebuilds the swapchain after a rotation or vsync change. Call before anything of this frame is recorded. */
    void takeOptions(){PsxOutputOptions next=PsxOutputOptions::current();if(next!=options){options=next;dropChain();}}
    VkPresentModeKHR presentMode(){
        if(options.vsync)return VK_PRESENT_MODE_FIFO_KHR;
        uint32_t count=0;if(vkGetPhysicalDeviceSurfacePresentModesKHR(physical,surface,&count,nullptr)!=VK_SUCCESS)return VK_PRESENT_MODE_FIFO_KHR;
        std::vector<VkPresentModeKHR> modes(count);if(vkGetPhysicalDeviceSurfacePresentModesKHR(physical,surface,&count,modes.data())<0)return VK_PRESENT_MODE_FIFO_KHR;
        // Mailbox replaces a picture still waiting, so nothing waits for the screen and nothing tears.
        for(VkPresentModeKHR wanted:{VK_PRESENT_MODE_MAILBOX_KHR,VK_PRESENT_MODE_IMMEDIATE_KHR})for(VkPresentModeKHR mode:modes)if(mode==wanted)return mode;
        return VK_PRESENT_MODE_FIFO_KHR;
    }
    VkImage upright=VK_NULL_HANDLE;VkDeviceMemory uprightMemory=VK_NULL_HANDLE;VkImageView uprightView=VK_NULL_HANDLE;std::vector<VkImageView> chainViews;std::vector<VkFramebuffer> framebuffers;
    VkRenderPass rotatePass=VK_NULL_HANDLE;VkDescriptorSetLayout rotateSetLayout=VK_NULL_HANDLE;VkPipelineLayout rotateLayout=VK_NULL_HANDLE;VkPipeline rotatePipeline=VK_NULL_HANDLE;VkDescriptorPool rotateDescriptors=VK_NULL_HANDLE;VkDescriptorSet rotateSet=VK_NULL_HANDLE;VkSampler rotateSampler=VK_NULL_HANDLE;
    void dropRotation(){
        for(VkFramebuffer f:framebuffers)vkDestroyFramebuffer(device,f,nullptr);framebuffers.clear();for(VkImageView v:chainViews)vkDestroyImageView(device,v,nullptr);chainViews.clear();
        if(rotatePipeline)vkDestroyPipeline(device,rotatePipeline,nullptr);if(rotateLayout)vkDestroyPipelineLayout(device,rotateLayout,nullptr);if(rotateDescriptors)vkDestroyDescriptorPool(device,rotateDescriptors,nullptr);if(rotateSetLayout)vkDestroyDescriptorSetLayout(device,rotateSetLayout,nullptr);
        if(rotateSampler)vkDestroySampler(device,rotateSampler,nullptr);if(rotatePass)vkDestroyRenderPass(device,rotatePass,nullptr);if(uprightView)vkDestroyImageView(device,uprightView,nullptr);if(upright)vkDestroyImage(device,upright,nullptr);if(uprightMemory)vkFreeMemory(device,uprightMemory,nullptr);
        rotatePipeline=VK_NULL_HANDLE;rotateLayout=VK_NULL_HANDLE;rotateDescriptors=VK_NULL_HANDLE;rotateSet=VK_NULL_HANDLE;rotateSetLayout=VK_NULL_HANDLE;rotateSampler=VK_NULL_HANDLE;rotatePass=VK_NULL_HANDLE;uprightView=VK_NULL_HANDLE;upright=VK_NULL_HANDLE;uprightMemory=VK_NULL_HANDLE;quarterTurns=0;
    }
    VkImageView colorView(VkImage image,VkFormat format){VkImageViewCreateInfo v{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};v.image=image;v.viewType=VK_IMAGE_VIEW_TYPE_2D;v.format=format;v.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};VkImageView view=VK_NULL_HANDLE;checked(vkCreateImageView(device,&v,nullptr,&view),"Create rotation image view");return view;}
    VkShaderModule shaderModule(const uint32_t* code,size_t bytes){VkShaderModuleCreateInfo s{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};s.codeSize=bytes;s.pCode=code;VkShaderModule module=VK_NULL_HANDLE;checked(vkCreateShaderModule(device,&s,nullptr,&module),"Create rotation shader");return module;}
    void createRotation(VkFormat format){
        VkImageCreateInfo image{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};image.imageType=VK_IMAGE_TYPE_2D;image.format=VK_FORMAT_R8G8B8A8_UNORM;image.extent={extent.width,extent.height,1};image.mipLevels=image.arrayLayers=1;image.samples=VK_SAMPLE_COUNT_1_BIT;image.tiling=VK_IMAGE_TILING_OPTIMAL;image.usage=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;image.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        checked(vkCreateImage(device,&image,nullptr,&upright),"Create upright image");VkMemoryRequirements r{};vkGetImageMemoryRequirements(device,upright,&r);VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};alloc.allocationSize=r.size;alloc.memoryTypeIndex=memoryType(r.memoryTypeBits,0);checked(vkAllocateMemory(device,&alloc,nullptr,&uprightMemory),"Allocate upright image");checked(vkBindImageMemory(device,upright,uprightMemory,0),"Bind upright image");uprightView=colorView(upright,VK_FORMAT_R8G8B8A8_UNORM);
        VkSamplerCreateInfo sampler{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};sampler.magFilter=sampler.minFilter=VK_FILTER_NEAREST;sampler.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;sampler.addressModeU=sampler.addressModeV=sampler.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;sampler.maxLod=0;checked(vkCreateSampler(device,&sampler,nullptr,&rotateSampler),"Create rotation sampler");
        // The fullscreen draw overwrites every pixel, so the previous contents are not loaded.
        VkAttachmentDescription attachment{};attachment.format=format;attachment.samples=VK_SAMPLE_COUNT_1_BIT;attachment.loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;attachment.storeOp=VK_ATTACHMENT_STORE_OP_STORE;attachment.stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;attachment.stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;attachment.initialLayout=VK_IMAGE_LAYOUT_UNDEFINED;attachment.finalLayout=VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkAttachmentReference colorRef{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};VkSubpassDescription subpass{};subpass.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS;subpass.colorAttachmentCount=1;subpass.pColorAttachments=&colorRef;
        // The acquire semaphore is waited at COLOR_ATTACHMENT_OUTPUT; order the layout transition after it.
        VkSubpassDependency dependency{};dependency.srcSubpass=VK_SUBPASS_EXTERNAL;dependency.dstSubpass=0;dependency.srcStageMask=dependency.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;dependency.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo pass{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};pass.attachmentCount=1;pass.pAttachments=&attachment;pass.subpassCount=1;pass.pSubpasses=&subpass;pass.dependencyCount=1;pass.pDependencies=&dependency;checked(vkCreateRenderPass(device,&pass,nullptr,&rotatePass),"Create rotation pass");
        for(VkImage swapImage:images){chainViews.push_back(colorView(swapImage,format));VkFramebufferCreateInfo f{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};f.renderPass=rotatePass;f.attachmentCount=1;f.pAttachments=&chainViews.back();f.width=chainExtent.width;f.height=chainExtent.height;f.layers=1;VkFramebuffer framebuffer=VK_NULL_HANDLE;checked(vkCreateFramebuffer(device,&f,nullptr,&framebuffer),"Create rotation framebuffer");framebuffers.push_back(framebuffer);}
        VkDescriptorSetLayoutBinding binding{};binding.binding=0;binding.descriptorType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;binding.descriptorCount=1;binding.stageFlags=VK_SHADER_STAGE_FRAGMENT_BIT;
        VkDescriptorSetLayoutCreateInfo setLayout{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};setLayout.bindingCount=1;setLayout.pBindings=&binding;checked(vkCreateDescriptorSetLayout(device,&setLayout,nullptr,&rotateSetLayout),"Create rotation set layout");
        VkDescriptorPoolSize poolSize{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,1};VkDescriptorPoolCreateInfo descriptors{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};descriptors.maxSets=1;descriptors.poolSizeCount=1;descriptors.pPoolSizes=&poolSize;checked(vkCreateDescriptorPool(device,&descriptors,nullptr,&rotateDescriptors),"Create rotation descriptor pool");
        VkDescriptorSetAllocateInfo set{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};set.descriptorPool=rotateDescriptors;set.descriptorSetCount=1;set.pSetLayouts=&rotateSetLayout;checked(vkAllocateDescriptorSets(device,&set,&rotateSet),"Allocate rotation descriptor");
        VkDescriptorImageInfo sampled{rotateSampler,uprightView,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};write.dstSet=rotateSet;write.dstBinding=0;write.descriptorCount=1;write.descriptorType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;write.pImageInfo=&sampled;vkUpdateDescriptorSets(device,1,&write,0,nullptr);
        VkPushConstantRange push{VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(int32_t)};VkPipelineLayoutCreateInfo layout{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};layout.setLayoutCount=1;layout.pSetLayouts=&rotateSetLayout;layout.pushConstantRangeCount=1;layout.pPushConstantRanges=&push;checked(vkCreatePipelineLayout(device,&layout,nullptr,&rotateLayout),"Create rotation pipeline layout");
        VkShaderModule vert=shaderModule(kPrerotateVert,sizeof(kPrerotateVert)),frag=VK_NULL_HANDLE;
        try{frag=shaderModule(kPrerotateFrag,sizeof(kPrerotateFrag));
            VkPipelineShaderStageCreateInfo stages[2]{{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO},{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO}};stages[0].stage=VK_SHADER_STAGE_VERTEX_BIT;stages[0].module=vert;stages[0].pName="main";stages[1].stage=VK_SHADER_STAGE_FRAGMENT_BIT;stages[1].module=frag;stages[1].pName="main";
            VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};VkPipelineInputAssemblyStateCreateInfo assembly{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};assembly.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            VkViewport viewport{0,0,float(chainExtent.width),float(chainExtent.height),0,1};VkRect2D scissor{{0,0},chainExtent};VkPipelineViewportStateCreateInfo view{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};view.viewportCount=1;view.pViewports=&viewport;view.scissorCount=1;view.pScissors=&scissor;
            VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};raster.polygonMode=VK_POLYGON_MODE_FILL;raster.cullMode=VK_CULL_MODE_NONE;raster.frontFace=VK_FRONT_FACE_COUNTER_CLOCKWISE;raster.lineWidth=1;
            VkPipelineMultisampleStateCreateInfo multisample{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};multisample.rasterizationSamples=VK_SAMPLE_COUNT_1_BIT;
            VkPipelineColorBlendAttachmentState blendAttachment{};blendAttachment.colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|VK_COLOR_COMPONENT_B_BIT|VK_COLOR_COMPONENT_A_BIT;VkPipelineColorBlendStateCreateInfo blend{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};blend.attachmentCount=1;blend.pAttachments=&blendAttachment;
            VkGraphicsPipelineCreateInfo pipeline{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};pipeline.stageCount=2;pipeline.pStages=stages;pipeline.pVertexInputState=&input;pipeline.pInputAssemblyState=&assembly;pipeline.pViewportState=&view;pipeline.pRasterizationState=&raster;pipeline.pMultisampleState=&multisample;pipeline.pColorBlendState=&blend;pipeline.layout=rotateLayout;pipeline.renderPass=rotatePass;
            checked(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&pipeline,nullptr,&rotatePipeline),"Create rotation pipeline");
        }catch(...){vkDestroyShaderModule(device,vert,nullptr);if(frag)vkDestroyShaderModule(device,frag,nullptr);throw;}
        vkDestroyShaderModule(device,vert,nullptr);vkDestroyShaderModule(device,frag,nullptr);
    }
    // Clear/blit/shader output goes here: the swapchain image itself, or the upright image when pre-rotating.
    VkImage drawTarget(uint32_t index)const{return quarterTurns?upright:images[index];}
    void finishTarget(uint32_t index){
        if(!quarterTurns){imageBarrier(images[index],VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,VK_ACCESS_TRANSFER_WRITE_BIT,0);return;}
        imageBarrier(upright,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT);
        VkRenderPassBeginInfo pass{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};pass.renderPass=rotatePass;pass.framebuffer=framebuffers[index];pass.renderArea={{0,0},chainExtent};vkCmdBeginRenderPass(command,&pass,VK_SUBPASS_CONTENTS_INLINE);
        int32_t turns=int32_t(quarterTurns);vkCmdBindPipeline(command,VK_PIPELINE_BIND_POINT_GRAPHICS,rotatePipeline);vkCmdBindDescriptorSets(command,VK_PIPELINE_BIND_POINT_GRAPHICS,rotateLayout,0,1,&rotateSet,0,nullptr);vkCmdPushConstants(command,rotateLayout,VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(turns),&turns);vkCmdDraw(command,3,1,0,0);vkCmdEndRenderPass(command);
    }
    void dropShared(){for(auto& allocation:sharedAllocations){vkDestroyImage(device,allocation.image,nullptr);vkFreeMemory(device,allocation.memory,nullptr);AHardwareBuffer_release(allocation.buffer);}sharedAllocations.clear();sharedImage=VK_NULL_HANDLE;sharedMemory=VK_NULL_HANDLE;sharedBuffer=nullptr;}
    void importShared(AHardwareBuffer* buffer,int w,int h){
        if(sharedBuffer==buffer)return;
        for(const auto& allocation:sharedAllocations)if(allocation.buffer==buffer){sharedBuffer=buffer;sharedImage=allocation.image;sharedMemory=allocation.memory;return;}
        if(sharedAllocations.size()>=4){idle();dropShared();}
        VkAndroidHardwareBufferFormatPropertiesANDROID format{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};VkAndroidHardwareBufferPropertiesANDROID properties{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID};properties.pNext=&format;checked(getHardwareProperties(device,buffer,&properties),"Shared buffer properties");
        if(format.format==VK_FORMAT_UNDEFINED||!(format.formatFeatures&VK_FORMAT_FEATURE_BLIT_SRC_BIT))throw std::runtime_error("Shared RGBA buffer cannot be presented");
        VkExternalMemoryImageCreateInfo external{VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO};external.handleTypes=VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
        VkImageCreateInfo image{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};image.pNext=&external;image.imageType=VK_IMAGE_TYPE_2D;image.format=format.format;image.extent={uint32_t(w),uint32_t(h),1};image.mipLevels=image.arrayLayers=1;image.samples=VK_SAMPLE_COUNT_1_BIT;image.tiling=VK_IMAGE_TILING_OPTIMAL;image.usage=VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;image.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        VkImage importedImage=VK_NULL_HANDLE;VkDeviceMemory importedMemory=VK_NULL_HANDLE;
        try{checked(vkCreateImage(device,&image,nullptr,&importedImage),"Import shared image");
            VkImportAndroidHardwareBufferInfoANDROID imported{VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID};imported.buffer=buffer;VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};dedicated.image=importedImage;dedicated.pNext=&imported;
            VkMemoryAllocateInfo memory{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};memory.pNext=&dedicated;memory.allocationSize=properties.allocationSize;memory.memoryTypeIndex=memoryType(properties.memoryTypeBits,0);checked(vkAllocateMemory(device,&memory,nullptr,&importedMemory),"Import shared memory");checked(vkBindImageMemory(device,importedImage,importedMemory,0),"Bind shared memory");
        }catch(...){if(importedImage)vkDestroyImage(device,importedImage,nullptr);if(importedMemory)vkFreeMemory(device,importedMemory,nullptr);throw;}
        AHardwareBuffer_acquire(buffer);sharedAllocations.push_back({buffer,importedImage,importedMemory});sharedBuffer=buffer;sharedImage=importedImage;sharedMemory=importedMemory;
    }
    void sharedBarrier(bool acquire){
        VkImageMemoryBarrier barrier{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};barrier.image=sharedImage;barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};barrier.srcQueueFamilyIndex=acquire?VK_QUEUE_FAMILY_FOREIGN_EXT:family;barrier.dstQueueFamilyIndex=acquire?family:VK_QUEUE_FAMILY_FOREIGN_EXT;barrier.oldLayout=acquire?VK_IMAGE_LAYOUT_GENERAL:VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;barrier.newLayout=acquire?VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL:VK_IMAGE_LAYOUT_GENERAL;barrier.srcAccessMask=acquire?0:VK_ACCESS_TRANSFER_READ_BIT;barrier.dstAccessMask=acquire?VK_ACCESS_TRANSFER_READ_BIT:0;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,0,nullptr,0,nullptr,1,&barrier);
    }
    uint32_t memoryType(uint32_t bits,VkMemoryPropertyFlags flags){VkPhysicalDeviceMemoryProperties p{};vkGetPhysicalDeviceMemoryProperties(physical,&p);for(uint32_t i=0;i<p.memoryTypeCount;i++)if((bits&(1u<<i)) && (p.memoryTypes[i].propertyFlags&flags)==flags)return i;throw std::runtime_error("Vulkan memory type unavailable");}
    void dropStaging(){
        if(mapped)vkUnmapMemory(device,stagingMemory);mapped=nullptr;
        if(staging)vkDestroyBuffer(device,staging,nullptr);staging=VK_NULL_HANDLE;
        if(stagingMemory)vkFreeMemory(device,stagingMemory,nullptr);stagingMemory=VK_NULL_HANDLE;
        stagingCapacity=0;stagingBytes=0;stagingAllocated=0;
    }
    void ensureStaging(VkDeviceSize required){
        if(required<=stagingCapacity)return;NativeTiming::Scope measured(timing,NativeTiming::VK_ALLOCATION);
        // CPU uploads alone need this buffer. Shared AHardwareBuffer frames do
        // not reserve an HD-sized host-visible allocation. Grow geometrically
        // for software resolution changes, bounded by the existing frame limit.
        VkDeviceSize capacity=65536;while(capacity<required)capacity*=2;
        capacity=std::min(capacity,VkDeviceSize(maxPixels)*4);
        VkBuffer next=VK_NULL_HANDLE;VkDeviceMemory memory=VK_NULL_HANDLE;void* data=nullptr;VkMemoryRequirements requirements{};
        try{
            VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};b.size=capacity;b.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT;b.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
            checked(vkCreateBuffer(device,&b,nullptr,&next),"Create upload buffer");vkGetBufferMemoryRequirements(device,next,&requirements);
            VkMemoryAllocateInfo m{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};m.allocationSize=requirements.size;m.memoryTypeIndex=memoryType(requirements.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            checked(vkAllocateMemory(device,&m,nullptr,&memory),"Allocate upload buffer");checked(vkBindBufferMemory(device,next,memory,0),"Bind upload buffer");checked(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&data),"Map upload buffer");
        }catch(...){if(data)vkUnmapMemory(device,memory);if(next)vkDestroyBuffer(device,next,nullptr);if(memory)vkFreeMemory(device,memory,nullptr);throw;}
        // Every upload caller has waited the previous submission's fence.
        dropStaging();staging=next;stagingMemory=memory;mapped=data;stagingCapacity=capacity;
        stagingBytes=capacity;stagingAllocated=requirements.size;stagingAllocations++;
    }
    void idle(){if(device){if(shadersTouched)armsx_shader_vk_queue_lock();vkDeviceWaitIdle(device);if(shadersTouched)armsx_shader_vk_queue_unlock();}}
    void dropChain(){previousJavaToken=0;idle();for(VkSemaphore s:hdFinished)if(s)vkDestroySemaphore(device,s,nullptr);hdFinished.clear();if(device)dropRotation();if(chain)vkDestroySwapchainKHR(device,chain,nullptr);chain=VK_NULL_HANDLE;images.clear();}
    void detach(){dropChain();if(surface)vkDestroySurfaceKHR(instance,surface,nullptr);surface=VK_NULL_HANDLE;if(window)ANativeWindow_release(window);window=nullptr;}
    void dropSource(){previousJavaToken=0;if(source)vkDestroyImage(device,source,nullptr);if(sourceMemory)vkFreeMemory(device,sourceMemory,nullptr);source=VK_NULL_HANDLE;sourceMemory=VK_NULL_HANDLE;sourceReady=false;}
    void imageBarrier(VkImage image,VkImageLayout from,VkImageLayout to,VkAccessFlags src,VkAccessFlags dst){VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};b.srcAccessMask=src;b.dstAccessMask=dst;b.oldLayout=from;b.newLayout=to;b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;b.image=image;b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,0,nullptr,0,nullptr,1,&b);}
    void waitFence(const char* operation){NativeTiming::Scope measured(timing,NativeTiming::VK_FENCE);checked(vkWaitForFences(device,1,&fence,VK_TRUE,UINT64_MAX),operation);}
    VkResult acquireImage(uint32_t* index){NativeTiming::Scope measured(timing,NativeTiming::VK_ACQUIRE);return vkAcquireNextImageKHR(device,chain,UINT64_MAX,acquired,VK_NULL_HANDLE,index);}
    VkResult presentImage(const VkPresentInfoKHR* info){NativeTiming::Scope measured(timing,NativeTiming::VK_PRESENT);return vkQueuePresentKHR(queue,info);}
    // Every caller waits before touching staging/imported images or acquiring a frame.
    // No submission occurs between that wait and recording: do not wait twice.
    void beginAfterFence(){checked(vkResetFences(device,1,&fence),"Reset fence");checked(vkResetCommandBuffer(command,0),"Reset command buffer");VkCommandBufferBeginInfo info{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};info.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;checked(vkBeginCommandBuffer(command,&info),"Begin display commands");}
    void submit(bool present,VkSemaphore finished=VK_NULL_HANDLE,VkSemaphore producer=VK_NULL_HANDLE){NativeTiming::Scope measured(timing,NativeTiming::VK_SUBMIT);if(!finished)finished=rendered;checked(vkEndCommandBuffer(command),"End display commands");VkPipelineStageFlags stages[2]={quarterTurns?VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT:VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT};VkSemaphore waits[2]={acquired,producer};VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};info.commandBufferCount=1;info.pCommandBuffers=&command;if(present){info.waitSemaphoreCount=producer?2:1;info.signalSemaphoreCount=1;info.pWaitSemaphores=waits;info.pWaitDstStageMask=stages;info.pSignalSemaphores=&finished;}if(shadersTouched)armsx_shader_vk_queue_lock();VkResult result=vkQueueSubmit(queue,1,&info,fence);if(shadersTouched)armsx_shader_vk_queue_unlock();checked(result,"Submit display");}
    void upload(const jint* pixels,int w,int h,bool rgba=false){if(w<1||h<1||int64_t(w)*h>maxPixels)throw std::runtime_error("Vulkan frame exceeds its upload buffer");
        ensureStaging(VkDeviceSize(w)*h*4);
        // Upload callers have waited the submission fence; presentation owns swapchain images, not this source.
        if(!source || w!=sourceW || h!=sourceH){dropSource();VkImageCreateInfo image{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};image.imageType=VK_IMAGE_TYPE_2D;image.format=VK_FORMAT_R8G8B8A8_UNORM;image.extent={uint32_t(w),uint32_t(h),1};image.mipLevels=image.arrayLayers=1;image.samples=VK_SAMPLE_COUNT_1_BIT;image.tiling=VK_IMAGE_TILING_OPTIMAL;image.usage=VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;image.sharingMode=VK_SHARING_MODE_EXCLUSIVE;checked(vkCreateImage(device,&image,nullptr,&source),"Create source image");VkMemoryRequirements r{};vkGetImageMemoryRequirements(device,source,&r);VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};alloc.allocationSize=r.size;alloc.memoryTypeIndex=memoryType(r.memoryTypeBits,0);checked(vkAllocateMemory(device,&alloc,nullptr,&sourceMemory),"Allocate source image");checked(vkBindImageMemory(device,source,sourceMemory,0),"Bind source image");sourceW=w;sourceH=h;}
        if(!pixels)return;
        if(rgba){std::memcpy(mapped,pixels,size_t(w)*h*4);return;}auto* out=static_cast<uint32_t*>(mapped);for(int i=0;i<w*h;i++){uint32_t v=uint32_t(pixels[i]);out[i]=(v&0xff00ff00u)|((v&255u)<<16)|((v>>16)&255u);}
    }
    // The caller has waited for the previous submission's fence. Copy Java pixels
    // into our persistent owned staging allocation, never pinning Java memory over a wait.
    void uploadJava(JNIEnv* env,jintArray pixels,int w,int h){
        upload(nullptr,w,h);env->GetIntArrayRegion(pixels,0,w*h,static_cast<jint*>(mapped));
        if(env->ExceptionCheck())return;javaUploadBytes+=uint64_t(w)*h*4;
        auto* out=static_cast<uint32_t*>(mapped);for(int i=0;i<w*h;i++){uint32_t v=out[i];out[i]=(v&0xff00ff00u)|((v&255u)<<16)|((v>>16)&255u);}
    }
    void copyUpload(){imageBarrier(source,sourceReady?VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL:VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,sourceReady?VK_ACCESS_TRANSFER_READ_BIT:0,VK_ACCESS_TRANSFER_WRITE_BIT);VkBufferImageCopy copy{};copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};copy.imageExtent={uint32_t(sourceW),uint32_t(sourceH),1};vkCmdCopyBufferToImage(command,staging,source,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&copy);imageBarrier(source,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT);sourceReady=true;}
    void createChain(){
        VkSurfaceCapabilitiesKHR caps{};checked(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical,surface,&caps),"Surface capabilities");if(!(caps.supportedUsageFlags&VK_IMAGE_USAGE_TRANSFER_DST_BIT))throw std::runtime_error("Vulkan surface cannot receive display transfers");uint32_t count=0;checked(vkGetPhysicalDeviceSurfaceFormatsKHR(physical,surface,&count,nullptr),"Surface formats");std::vector<VkSurfaceFormatKHR> formats(count);checked(vkGetPhysicalDeviceSurfaceFormatsKHR(physical,surface,&count,formats.data()),"Surface formats");if(formats.empty())throw std::runtime_error("No Vulkan surface format");auto format=formats[0];if(format.format==VK_FORMAT_UNDEFINED)format.format=VK_FORMAT_R8G8B8A8_UNORM;for(auto f:formats)if(f.format==VK_FORMAT_R8G8B8A8_UNORM || f.format==VK_FORMAT_B8G8R8A8_UNORM){format=f;break;}
        VkFormatProperties destination{},src{};vkGetPhysicalDeviceFormatProperties(physical,format.format,&destination);vkGetPhysicalDeviceFormatProperties(physical,VK_FORMAT_R8G8B8A8_UNORM,&src);if(!(destination.optimalTilingFeatures&VK_FORMAT_FEATURE_BLIT_DST_BIT)||!(src.optimalTilingFeatures&VK_FORMAT_FEATURE_BLIT_SRC_BIT))throw std::runtime_error("Vulkan image scaling unsupported");linear=(src.optimalTilingFeatures&VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)!=0;
        extent=caps.currentExtent;if(extent.width==UINT32_MAX){extent.width=std::clamp(uint32_t(std::max(1,ANativeWindow_getWidth(window))),caps.minImageExtent.width,caps.maxImageExtent.width);extent.height=std::clamp(uint32_t(std::max(1,ANativeWindow_getHeight(window))),caps.minImageExtent.height,caps.maxImageExtent.height);}
        VkSwapchainCreateInfoKHR info{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};info.surface=surface;info.minImageCount=std::max(2u,caps.minImageCount);if(caps.maxImageCount)info.minImageCount=std::min(info.minImageCount,caps.maxImageCount);info.imageFormat=format.format;info.imageColorSpace=format.colorSpace;info.imageArrayLayers=1;info.imageUsage=VK_IMAGE_USAGE_TRANSFER_DST_BIT;info.imageSharingMode=VK_SHARING_MODE_EXCLUSIVE;
        // `extent` stays the upright (window-orientation) size used for layout; Android reports the
        // swapchain size for a rotated transform with width and height exchanged.
        quarterTurns=0;windowExtent=chainExtent=extent;
        switch(caps.currentTransform){case VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR:quarterTurns=1;break;case VK_SURFACE_TRANSFORM_ROTATE_180_BIT_KHR:quarterTurns=2;break;case VK_SURFACE_TRANSFORM_ROTATE_270_BIT_KHR:quarterTurns=3;break;default:break;}
        if(quarterTurns&1)chainExtent={extent.height,extent.width};
        bool fitsChain=chainExtent.width>=caps.minImageExtent.width&&chainExtent.width<=caps.maxImageExtent.width&&chainExtent.height>=caps.minImageExtent.height&&chainExtent.height<=caps.maxImageExtent.height;
        const bool canTurn=!rotationFailed&&(caps.supportedUsageFlags&VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)&&(destination.optimalTilingFeatures&VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT);
        if(!canTurn||!fitsChain){quarterTurns=0;chainExtent=extent;}
        const bool panelTurned=quarterTurns!=0;
        if(canTurn&&options.turns){quarterTurns=(quarterTurns+uint32_t(options.turns))&3;if(options.turns&1)std::swap(extent.width,extent.height);}
        if(quarterTurns)info.imageUsage|=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        if(panelTurned)info.preTransform=caps.currentTransform;
        else{if(!(caps.supportedTransforms&VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR))throw std::runtime_error("Vulkan upright surface transform unavailable");info.preTransform=VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;}
        info.imageExtent=chainExtent;info.compositeAlpha=(caps.supportedCompositeAlpha&VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)?VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR:VkCompositeAlphaFlagBitsKHR(caps.supportedCompositeAlpha&(~caps.supportedCompositeAlpha+1));info.presentMode=presentMode();info.clipped=VK_TRUE;checked(vkCreateSwapchainKHR(device,&info,nullptr,&chain),"Create display swapchain");chainCapabilities=caps;chainBuilds++;checked(vkGetSwapchainImagesKHR(device,chain,&count,nullptr),"Swapchain images");images.resize(count);checked(vkGetSwapchainImagesKHR(device,chain,&count,images.data()),"Swapchain images");
        // A driver that refuses the rotation pass falls back to identity presentation, as before.
        if(quarterTurns){try{createRotation(format.format);}catch(const std::exception&){dropChain();rotationFailed=true;createChain();}}
    }
    bool surfaceChanged(){
        VkSurfaceCapabilitiesKHR caps{};checked(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical,surface,&caps),"Updated surface capabilities");
        VkExtent2D desired=caps.currentExtent;if(desired.width==UINT32_MAX){desired.width=std::clamp(uint32_t(std::max(1,ANativeWindow_getWidth(window))),caps.minImageExtent.width,caps.maxImageExtent.width);desired.height=std::clamp(uint32_t(std::max(1,ANativeWindow_getHeight(window))),caps.minImageExtent.height,caps.maxImageExtent.height);}
        return desired.width!=windowExtent.width||desired.height!=windowExtent.height||caps.currentTransform!=chainCapabilities.currentTransform||caps.supportedTransforms!=chainCapabilities.supportedTransforms||caps.minImageCount!=chainCapabilities.minImageCount||caps.maxImageCount!=chainCapabilities.maxImageCount||caps.supportedUsageFlags!=chainCapabilities.supportedUsageFlags||caps.supportedCompositeAlpha!=chainCapabilities.supportedCompositeAlpha;
    }
    bool finishPresent(VkResult result,const char* operation){
        if(result==VK_ERROR_OUT_OF_DATE_KHR){outdatedPresents++;dropChain();return false;}
        if(result==VK_SUBOPTIMAL_KHR){
            // Presentation succeeded. Android can repeat this for a stable identity
            // transform: rebuilding the same swapchain every field achieves nothing.
            suboptimalPresents++;presented++;if(surfaceChanged())dropChain();return true;
        }
        checked(result,operation);presented++;return true;
    }
    // After the fence wait, before recording. A device that cannot run the compute passes keeps presenting normally.
    bool prepareFrameGen(int w,int h){try{frameGen.attach(physical,device);frameGen.resize(w,h);if(captureReset)frameGen.reset();captureReset=false;return true;}catch(const std::exception& error){frameGenError=error.what();frameGen.destroy();captureMode=0;captureFailed=true;return false;}}
    void submitCapture(VkSemaphore producer){NativeTiming::Scope measured(timing,NativeTiming::VK_SUBMIT);checked(vkEndCommandBuffer(command),"End frame capture");VkPipelineStageFlags stage=VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};info.commandBufferCount=1;info.pCommandBuffers=&command;if(producer){info.waitSemaphoreCount=1;info.pWaitSemaphores=&producer;info.pWaitDstStageMask=&stage;}if(shadersTouched)armsx_shader_vk_queue_lock();VkResult result=vkQueueSubmit(queue,1,&info,fence);if(shadersTouched)armsx_shader_vk_queue_unlock();checked(result,"Submit frame capture");}
    void captured(bool filter){captureMode=0;frameGenFilter=filter;previousJavaToken=0;}
    bool useWindow(JNIEnv* env,jobject target){ANativeWindow* requested=ANativeWindow_fromSurface(env,target);if(!requested)return false;if(requested!=window){detach();window=requested;VkAndroidSurfaceCreateInfoKHR s{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};s.window=window;checked(vkCreateAndroidSurfaceKHR(instance,&s,nullptr,&surface),"Create generated-frame surface");VkBool32 supported=VK_FALSE;checked(vkGetPhysicalDeviceSurfaceSupportKHR(physical,family,surface,&supported),"Generated-frame presentation support");if(!supported)throw std::runtime_error("Vulkan queue cannot present this surface");}else ANativeWindow_release(requested);return true;}
public:
    PsxVulkanContext gpuContext(){return{physical,device,queue,family,armsx_shader_vk_queue_lock,armsx_shader_vk_queue_unlock,[](void* owner,VkImage image){static_cast<Output*>(owner)->forgetImage(image);},this,orderedColor};}
    void forgetImage(VkImage image){
        if(directImage!=image)return;idle();directImage=VK_NULL_HANDLE;lastInputValid=false;
        // Postprocessing owns its sampled input copy. Retiring a movie/menu
        // scanout must not tear down and recompile the active shader chain.
        previousJavaToken=0;
    }
    bool presentDirect(JNIEnv* env,jobject target,VkImage image,int w,int h,bool filter,jlong token){
        takeOptions();
        if(captureMode){waitFence("Native Vulkan capture fence");if(prepareFrameGen(w,h)){beginAfterFence();imageBarrier(image,VK_IMAGE_LAYOUT_GENERAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_ACCESS_SHADER_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT);frameGen.recordCapture(command,image,captureMode==2);fgLog.captured(captureMode==2);imageBarrier(image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_GENERAL,VK_ACCESS_TRANSFER_READ_BIT,VK_ACCESS_SHADER_WRITE_BIT);submitCapture(VK_NULL_HANDLE);captured(filter);return true;}}
        for(int attempt=0;attempt<2;attempt++){
            std::unique_ptr<ANativeWindow,decltype(&ANativeWindow_release)> requested(ANativeWindow_fromSurface(env,target),ANativeWindow_release);if(!requested)return false;
            int targetW=ANativeWindow_getWidth(requested.get()),targetH=ANativeWindow_getHeight(requested.get());
            if(image==directImage&&token>0&&token==previousJavaToken&&requested.get()==window&&chain&&targetW==previousJavaWindowW&&targetH==previousJavaWindowH&&filter==previousJavaFilter&&!needsPresent()){reused++;return true;}
            waitFence("Native Vulkan display fence");
            if(requested.get()!=window){detach();window=requested.release();VkAndroidSurfaceCreateInfoKHR create{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};create.window=window;checked(vkCreateAndroidSurfaceKHR(instance,&create,nullptr,&surface),"Create native Vulkan surface");VkBool32 supported=VK_FALSE;checked(vkGetPhysicalDeviceSurfaceSupportKHR(physical,family,surface,&supported),"Native Vulkan presentation support");if(!supported)throw std::runtime_error("Native Vulkan queue cannot present");}
            if(!chain)createChain();uint32_t index=0;VkResult result=acquireImage(&index);if(result==VK_ERROR_OUT_OF_DATE_KHR){dropChain();continue;}if(result!=VK_SUBOPTIMAL_KHR)checked(result,"Acquire native Vulkan display image");
            if(hdFinished.empty()){hdFinished.resize(images.size(),VK_NULL_HANDLE);VkSemaphoreCreateInfo semaphore{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};for(auto& item:hdFinished)checked(vkCreateSemaphore(device,&semaphore,nullptr,&item),"Native Vulkan presentation semaphore");}
            VkSemaphore finished=hdFinished[index];beginAfterFence();
            imageBarrier(image,VK_IMAGE_LAYOUT_GENERAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_ACCESS_SHADER_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT|VK_ACCESS_SHADER_READ_BIT);
            imageBarrier(drawTarget(index),VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,VK_ACCESS_TRANSFER_WRITE_BIT);VkClearColorValue black{};VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdClearColorImage(command,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&black,1,&range);
            VkMemoryBarrier order{VK_STRUCTURE_TYPE_MEMORY_BARRIER};order.srcAccessMask=order.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,1,&order,0,nullptr,0,nullptr);
            auto rect=psxDisplayRect(int(extent.width),int(extent.height),w,h,outputAspect,outputStretch,outputInteger,outputWindow);bool usedShader=drawShader(image,w,h,drawTarget(index),rect);
            if(!usedShader){VkImageBlit blit{};blit.srcSubresource=blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.srcOffsets[1]={w,h,1};blit.dstOffsets[0]={rect.x,rect.y,0};blit.dstOffsets[1]={rect.x+rect.w,rect.y+rect.h,1};VkFormatProperties format{};vkGetPhysicalDeviceFormatProperties(physical,VK_FORMAT_R8G8B8A8_UNORM,&format);vkCmdBlitImage(command,image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&blit,filter&&(format.optimalTilingFeatures&VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT)?VK_FILTER_LINEAR:VK_FILTER_NEAREST);}
            imageBarrier(image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_GENERAL,VK_ACCESS_TRANSFER_READ_BIT|VK_ACCESS_SHADER_READ_BIT,VK_ACCESS_SHADER_WRITE_BIT);finishTarget(index);submit(true,finished);
            VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};present.waitSemaphoreCount=1;present.pWaitSemaphores=&finished;present.swapchainCount=1;present.pSwapchains=&chain;present.pImageIndices=&index;
            if(shadersTouched)armsx_shader_vk_queue_lock();result=presentImage(&present);if(shadersTouched)armsx_shader_vk_queue_unlock();if(!finishPresent(result,"Present native Vulkan image"))continue;
            directImage=image;lastInputShared=false;lastInputValid=true;lastDisplayedShader=usedShader;displayedBlack=false;frameGenShown=false;lastW=w;lastH=h;previousJavaToken=token;previousJavaWindowW=targetW;previousJavaWindowH=targetH;previousJavaFilter=filter;return true;
        }
        return false;
    }
    std::string name;
    void profile(bool enabled){timing.enabled.store(enabled);}
    jlongArray timings(JNIEnv* env){return timing.snapshot(env);}
    Output(int capacity=1024*512):maxPixels(capacity){if(capacity<1||capacity>1024*512*25)throw std::runtime_error("Invalid Vulkan frame capacity");try{
        const char* extensions[]={VK_KHR_SURFACE_EXTENSION_NAME,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};app.pApplicationName="PSX Lab";uint32_t loaderVersion=VK_API_VERSION_1_0;auto enumerateVersion=reinterpret_cast<PFN_vkEnumerateInstanceVersion>(vkGetInstanceProcAddr(nullptr,"vkEnumerateInstanceVersion"));if(enumerateVersion)checked(enumerateVersion(&loaderVersion),"Vulkan loader version");app.apiVersion=loaderVersion>=VK_API_VERSION_1_1?VK_API_VERSION_1_1:VK_API_VERSION_1_0;VkInstanceCreateInfo create{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};create.pApplicationInfo=&app;create.enabledExtensionCount=2;create.ppEnabledExtensionNames=extensions;checked(vkCreateInstance(&create,nullptr,&instance),"Create Vulkan instance");uint32_t count=0;checked(vkEnumeratePhysicalDevices(instance,&count,nullptr),"Enumerate Vulkan devices");std::vector<VkPhysicalDevice> candidates(count);checked(vkEnumeratePhysicalDevices(instance,&count,candidates.data()),"Enumerate Vulkan devices");for(VkPhysicalDevice p:candidates){uint32_t n=0;vkGetPhysicalDeviceQueueFamilyProperties(p,&n,nullptr);std::vector<VkQueueFamilyProperties> families(n);vkGetPhysicalDeviceQueueFamilyProperties(p,&n,families.data());for(uint32_t i=0;i<n;i++)if(families[i].queueFlags&VK_QUEUE_GRAPHICS_BIT){physical=p;family=i;break;}if(physical)break;}if(!physical)throw std::runtime_error("No Vulkan graphics device");VkPhysicalDeviceProperties properties{};vkGetPhysicalDeviceProperties(physical,&properties);name=properties.deviceName;
        float priority=1;VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};q.queueFamilyIndex=family;q.queueCount=1;q.pQueuePriorities=&priority;const char* swapchain=VK_KHR_SWAPCHAIN_EXTENSION_NAME;VkDeviceCreateInfo d{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};d.queueCreateInfoCount=1;d.pQueueCreateInfos=&q;std::vector<const char*> deviceExtensions{swapchain};
        VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT orderedFeatures{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT};
        if(app.apiVersion>=VK_API_VERSION_1_1&&properties.apiVersion>=VK_API_VERSION_1_1){uint32_t count=0;checked(vkEnumerateDeviceExtensionProperties(physical,nullptr,&count,nullptr),"Vulkan extension count");std::vector<VkExtensionProperties> available(count);checked(vkEnumerateDeviceExtensionProperties(physical,nullptr,&count,available.data()),"Vulkan extensions");auto has=[&](const char* name){return std::any_of(available.begin(),available.end(),[&](const auto& e){return std::strcmp(e.extensionName,name)==0;});};if(has(VK_EXT_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME)||has(VK_ARM_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME)){
            VkPhysicalDeviceFeatures2 features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};features.pNext=&orderedFeatures;vkGetPhysicalDeviceFeatures2(physical,&features);
            orderedColor=orderedFeatures.rasterizationOrderColorAttachmentAccess;
            if(orderedColor){deviceExtensions.push_back(has(VK_EXT_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME)?VK_EXT_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME:VK_ARM_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME);orderedFeatures.rasterizationOrderDepthAttachmentAccess=orderedFeatures.rasterizationOrderStencilAttachmentAccess=VK_FALSE;d.pNext=&orderedFeatures;}
        }sharedSupported=has(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME)&&has(VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);if(sharedSupported){deviceExtensions.push_back(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);deviceExtensions.push_back(VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);sharedAsync=has(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);if(sharedAsync)deviceExtensions.push_back(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);}}
        d.enabledExtensionCount=deviceExtensions.size();d.ppEnabledExtensionNames=deviceExtensions.data();checked(vkCreateDevice(physical,&d,nullptr,&device),"Create Vulkan device");vkGetDeviceQueue(device,family,0,&queue);getHardwareProperties=reinterpret_cast<PFN_vkGetAndroidHardwareBufferPropertiesANDROID>(vkGetDeviceProcAddr(device,"vkGetAndroidHardwareBufferPropertiesANDROID"));sharedSupported=sharedSupported&&getHardwareProperties;importReadyFd=reinterpret_cast<PFN_vkImportSemaphoreFdKHR>(vkGetDeviceProcAddr(device,"vkImportSemaphoreFdKHR"));sharedAsync=sharedSupported&&sharedAsync&&importReadyFd;
        if(sharedAsync){auto query=reinterpret_cast<PFN_vkGetPhysicalDeviceExternalSemaphoreProperties>(vkGetInstanceProcAddr(instance,"vkGetPhysicalDeviceExternalSemaphoreProperties"));VkPhysicalDeviceExternalSemaphoreInfo info{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO};info.handleType=VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;VkExternalSemaphoreProperties result{VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES};if(query)query(physical,&info,&result);sharedAsync=query&&(result.externalSemaphoreFeatures&VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT);}

        VkCommandPoolCreateInfo p{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};p.queueFamilyIndex=family;p.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;checked(vkCreateCommandPool(device,&p,nullptr,&pool),"Create command pool");VkCommandBufferAllocateInfo a{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};a.commandPool=pool;a.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;a.commandBufferCount=1;checked(vkAllocateCommandBuffers(device,&a,&command),"Allocate command buffer");VkFenceCreateInfo f{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};f.flags=VK_FENCE_CREATE_SIGNALED_BIT;checked(vkCreateFence(device,&f,nullptr,&fence),"Create fence");VkSemaphoreCreateInfo s{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};checked(vkCreateSemaphore(device,&s,nullptr,&acquired),"Create acquire semaphore");checked(vkCreateSemaphore(device,&s,nullptr,&rendered),"Create present semaphore");if(sharedAsync)checked(vkCreateSemaphore(device,&s,nullptr,&producerReady),"Create shared producer semaphore");
        armsx_shader_vk_device_t shaderDevice{vkGetInstanceProcAddr,instance,physical,device,queue,family};armsx_shader_vk_attach(&shaderDevice);
    }catch(...){destroy();throw;}}
    void configureDisplay(float aspect,bool stretch,bool integerScale){
        double next=std::isfinite(aspect)&&aspect>=0.1f&&aspect<=10.f?aspect:4.0/3.0;
        if(outputAspect==next&&outputStretch==stretch&&outputInteger==integerScale)return;
        outputAspect=next;outputStretch=stretch;outputInteger=integerScale;previousJavaToken=0;
    }
    void configureWindow(float x,float y,float w,float h){PsxDisplayWindow next{x,y,w,h};if(next.x==outputWindow.x&&next.y==outputWindow.y&&next.w==outputWindow.w&&next.h==outputWindow.h)return;outputWindow=next;previousJavaToken=0;}
    ~Output(){destroy();}
    void destroy(){if(device)psx_shader_detach(device);idle();detach();if(device){frameGen.destroy();stereo.destroy();dropShared();dropSource();dropStaging();if(producerReady)vkDestroySemaphore(device,producerReady,nullptr);if(acquired)vkDestroySemaphore(device,acquired,nullptr);if(rendered)vkDestroySemaphore(device,rendered,nullptr);if(fence)vkDestroyFence(device,fence,nullptr);if(pool)vkDestroyCommandPool(device,pool,nullptr);vkDestroyDevice(device,nullptr);device=VK_NULL_HANDLE;}if(instance){vkDestroyInstance(instance,nullptr);instance=VK_NULL_HANDLE;}}
    bool present(JNIEnv* env,jobject target,const jint* pixels,int w,int h,bool filter,bool rgba=false,jintArray javaPixels=nullptr,jlong frameToken=0){
        // Android may resize a newly attached surface between creation and acquisition.
        for(int attempt=0;attempt<2;attempt++)if(presentOnce(env,target,pixels,w,h,filter,rgba,javaPixels,frameToken))return true;
        return false;
    }
    bool presentOnce(JNIEnv* env,jobject target,const jint* pixels,int w,int h,bool filter,bool rgba,jintArray javaPixels,jlong frameToken){
        takeOptions();
        if(captureMode){waitFence("Capture fence");if(prepareFrameGen(w,h)){if(javaPixels){uploadJava(env,javaPixels,w,h);if(env->ExceptionCheck())return false;}else upload(pixels,w,h,rgba);if(javaPixels||!rgba){nativeW=w;nativeH=h;}beginAfterFence();copyUpload();frameGen.recordCapture(command,source,captureMode==2);fgLog.captured(captureMode==2);submitCapture(VK_NULL_HANDLE);captured(filter);return true;}}
        std::unique_ptr<ANativeWindow,decltype(&ANativeWindow_release)> requested(ANativeWindow_fromSurface(env,target),ANativeWindow_release);if(!requested)return false;
        int targetW=ANativeWindow_getWidth(requested.get()),targetH=ANativeWindow_getHeight(requested.get());
        // An unchanged picture remains in the compositor. Do not upload or submit it again.
        // Retain window identity, dimensions and filter in the key so recreation/resize redraws.
        bool sameInput=javaPixels&&frameToken>0&&frameToken==previousJavaToken&&requested.get()==window&&chain&&sourceReady&&sourceW==w&&sourceH==h&&targetW==previousJavaWindowW&&targetH==previousJavaWindowH&&filter==previousJavaFilter;
        if(sameInput&&!needsPresent()){reused++;return true;}
        waitFence("Display fence");
        if(requested.get()!=window){detach();window=requested.release();VkAndroidSurfaceCreateInfoKHR s{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};s.window=window;checked(vkCreateAndroidSurfaceKHR(instance,&s,nullptr,&surface),"Create Android Vulkan surface");VkBool32 supported=VK_FALSE;checked(vkGetPhysicalDeviceSurfaceSupportKHR(physical,family,surface,&supported),"Presentation support");if(!supported)throw std::runtime_error("Vulkan queue cannot present this surface");}else requested.reset();
        if(!chain)createChain();uint32_t index=0;VkResult r=acquireImage(&index);if(r==VK_ERROR_OUT_OF_DATE_KHR){dropChain();return false;}if(r!=VK_SUBOPTIMAL_KHR)checked(r,"Acquire display image");
        VkSemaphore finished=VK_NULL_HANDLE;
        // Per-image semaphores remain owned by presentation until that image is acquired again.
        {if(hdFinished.empty()){hdFinished.resize(images.size(),VK_NULL_HANDLE);VkSemaphoreCreateInfo info{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};for(auto& semaphore:hdFinished)checked(vkCreateSemaphore(device,&info,nullptr,&semaphore),"HD presentation semaphore");}finished=hdFinished[index];}
        if(!sameInput){if(javaPixels){uploadJava(env,javaPixels,w,h);if(env->ExceptionCheck())return false;}else upload(pixels,w,h,rgba);}if(javaPixels||!rgba){nativeW=w;nativeH=h;}beginAfterFence();if(!sameInput)copyUpload();imageBarrier(drawTarget(index),VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,VK_ACCESS_TRANSFER_WRITE_BIT);VkClearColorValue black{{0,0,0,1}};VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdClearColorImage(command,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&black,1,&range);
        VkMemoryBarrier order{VK_STRUCTURE_TYPE_MEMORY_BARRIER};order.srcAccessMask=order.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,1,&order,0,nullptr,0,nullptr);
        auto rect=psxDisplayRect(int(extent.width),int(extent.height),w,h,outputAspect,outputStretch,outputInteger,outputWindow);int dw=rect.w,dh=rect.h,x=rect.x,y=rect.y;VkImageBlit blit{};blit.srcSubresource=blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.srcOffsets[1]={w,h,1};blit.dstOffsets[0]={x,y,0};blit.dstOffsets[1]={x+dw,y+dh,1};bool usedShader=drawShader(source,w,h,drawTarget(index),rect);if(!usedShader)vkCmdBlitImage(command,source,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&blit,filter&&linear?VK_FILTER_LINEAR:VK_FILTER_NEAREST);finishTarget(index);submit(true,finished);
        VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};p.waitSemaphoreCount=1;p.pWaitSemaphores=&finished;p.swapchainCount=1;p.pSwapchains=&chain;p.pImageIndices=&index;if(shadersTouched)armsx_shader_vk_queue_lock();r=presentImage(&p);if(shadersTouched)armsx_shader_vk_queue_unlock();if(!finishPresent(r,"Present display image"))return false;previousJavaToken=javaPixels&&chain?frameToken:0;previousJavaWindowW=targetW;previousJavaWindowH=targetH;previousJavaFilter=filter;lastDisplayedShader=usedShader;displayedBlack=false;frameGenShown=false;directImage=VK_NULL_HANDLE;lastInputShared=false;lastInputValid=true;lastW=w;lastH=h;return true;
    }
    bool needsPresent()const{return psx_shader_requested()||(psxstereo::enabled()&&!stereoFailed)||stereoShown||lastDisplayedShader||displayedBlack||frameGenShown||captureMode!=0||PsxOutputOptions::current()!=options;}
    void nativeDimensions(int w,int h){nativeW=w;nativeH=h;}
    /** Both eyes' views instead of the plain picture. A device that cannot do it keeps presenting normally. */
    bool drawStereo(VkImage input,int w,int h,VkImage target){
        stereoShown=false;if(!psxstereo::enabled()||stereoFailed)return false;
        const psxstereo::Map& map=psxstereo::currentMap();
        try{stereo.prepare(physical,device,w,h,std::max(1,map.width),std::max(1,map.height),int(extent.width),int(extent.height));}
        catch(const std::exception& error){stereoFailed=true;stereo.destroy();__android_log_print(ANDROID_LOG_WARN,"PSXStereo","3D output unavailable: %s",error.what());return false;}
        stereo.record(command,input,target,map,psxstereo::eyes(int(extent.width),int(extent.height),w,h,outputAspect,outputStretch,outputInteger,outputWindow,psxstereo::settings().layout));
        return stereoShown=true;
    }
    bool drawShader(VkImage input,int w,int h,VkImage target,const PsxDisplayRect& rect){
        if(drawStereo(input,w,h,target))return true;
        if(!psx_shader_requested()&&!shadersTouched)return false;shadersTouched=true;
        armsx_shader_vk_frame_t frame{};frame.cmd=command;frame.source=input;frame.source_format=VK_FORMAT_R8G8B8A8_UNORM;
        frame.source_width=w;frame.source_height=h;frame.target=target;frame.target_width=int(extent.width);frame.target_height=int(extent.height);
        frame.dst_x=rect.x;frame.dst_y=rect.y;frame.dst_w=rect.w;frame.dst_h=rect.h;frame.native_width=nativeW>0?nativeW:w;frame.native_height=nativeH>0?nativeH:h;
        return armsx_shader_vk_render(&frame);
    }
    bool presentStored(JNIEnv* env,jobject target,bool black){
        if(!black&&(!lastInputValid||!psx_shader_active()))return false;
        waitFence("Repeated display fence");
        std::unique_ptr<ANativeWindow,decltype(&ANativeWindow_release)> requested(ANativeWindow_fromSurface(env,target),ANativeWindow_release);
        if(!requested||requested.get()!=window)return false;if(!chain)createChain();uint32_t index=0;
        VkResult r=acquireImage(&index);if(r==VK_ERROR_OUT_OF_DATE_KHR){dropChain();return false;}if(r!=VK_SUBOPTIMAL_KHR)checked(r,"Acquire repeated image");
        if(hdFinished.empty()){hdFinished.resize(images.size(),VK_NULL_HANDLE);VkSemaphoreCreateInfo info{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};for(auto& semaphore:hdFinished)checked(vkCreateSemaphore(device,&info,nullptr,&semaphore),"Repeated presentation semaphore");}VkSemaphore finished=hdFinished[index];
        bool usedShader=false;beginAfterFence();if(!black&&lastInputShared)sharedBarrier(true);if(!black&&directImage)imageBarrier(directImage,VK_IMAGE_LAYOUT_GENERAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_ACCESS_SHADER_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT|VK_ACCESS_SHADER_READ_BIT);imageBarrier(drawTarget(index),VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,VK_ACCESS_TRANSFER_WRITE_BIT);
        VkClearColorValue clear{{0,0,0,1}};VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdClearColorImage(command,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&clear,1,&range);
        if(!black){VkMemoryBarrier order{VK_STRUCTURE_TYPE_MEMORY_BARRIER};order.srcAccessMask=order.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,1,&order,0,nullptr,0,nullptr);
            auto rect=psxDisplayRect(int(extent.width),int(extent.height),lastW,lastH,outputAspect,outputStretch,outputInteger,outputWindow);
            usedShader=drawShader(lastInputShared?sharedImage:directImage?directImage:source,lastW,lastH,drawTarget(index),rect);if(!usedShader){
                VkImageBlit blit{};blit.srcSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.srcOffsets[1]={lastW,lastH,1};blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.dstOffsets[0]={rect.x,rect.y,0};blit.dstOffsets[1]={rect.x+rect.w,rect.y+rect.h,1};vkCmdBlitImage(command,lastInputShared?sharedImage:directImage?directImage:source,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&blit,VK_FILTER_NEAREST);
            }
            if(lastInputShared)sharedBarrier(false);if(directImage)imageBarrier(directImage,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_GENERAL,VK_ACCESS_TRANSFER_READ_BIT|VK_ACCESS_SHADER_READ_BIT,VK_ACCESS_SHADER_WRITE_BIT);
        }
        finishTarget(index);submit(true,finished);
        VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};p.waitSemaphoreCount=1;p.pWaitSemaphores=&finished;p.swapchainCount=1;p.pSwapchains=&chain;p.pImageIndices=&index;
        if(shadersTouched)armsx_shader_vk_queue_lock();r=presentImage(&p);if(shadersTouched)armsx_shader_vk_queue_unlock();if(black)previousJavaToken=0;
        bool shown=finishPresent(r,black?"Present black frame":"Present shader subframe");if(shown){displayedBlack=black;lastDisplayedShader=usedShader;}return shown&&(black||usedShader);
    }
    void requestCapture(bool estimate,bool reset){captureMode=estimate?2:1;captureReset=captureReset||reset;}
    /** True when the last requestCapture() was taken by a present call; clears an untaken one. */
    // A failed setup is not a capture: false here makes Java read frameGenError and show it in the status.
    bool finishCapture(){bool taken=captureMode==0&&!captureFailed;captureMode=0;captureFailed=false;return taken;}
    uint64_t generatedCount()const{return generatedFrames.load();}
    const std::string& frameGenFailure()const{return frameGenError;}
    /** Show the history: t < 1 an interpolated picture, otherwise the newest captured frame. */
    bool presentFrameGen(JNIEnv* env,jobject target,float t){
        if(!frameGen.attached()||frameGen.width()<1)return false;
        takeOptions();
        bool generated=t<1.0f&&frameGen.canInterpolate();
        fgLog.presented(generated);if(fgLog.due()){uint32_t e=0,b=0,z=0;waitFence("Frame generation stats");try{frameGen.readStats(&e,&b,&z);}catch(const std::exception&){}fgLog.report("vulkan",frameGen.width(),frameGen.height(),frameGen.canInterpolate(),e,b,z);}
        for(int attempt=0;attempt<2;attempt++){
            waitFence("Generated frame fence");if(!useWindow(env,target))return false;if(!chain)createChain();uint32_t index=0;VkResult r=acquireImage(&index);if(r==VK_ERROR_OUT_OF_DATE_KHR){dropChain();continue;}if(r!=VK_SUBOPTIMAL_KHR)checked(r,"Acquire generated frame image");
            if(hdFinished.empty()){hdFinished.resize(images.size(),VK_NULL_HANDLE);VkSemaphoreCreateInfo info{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};for(auto& semaphore:hdFinished)checked(vkCreateSemaphore(device,&info,nullptr,&semaphore),"Generated frame semaphore");}VkSemaphore finished=hdFinished[index];
            beginAfterFence();
            if(generated)frameGen.recordInterpolate(command,t,!frameGenFilter);
            VkImage picture=generated?frameGen.output():frameGen.newest();int w=frameGen.width(),h=frameGen.height();
            frameGen.presentable(command,picture);
            imageBarrier(drawTarget(index),VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,VK_ACCESS_TRANSFER_WRITE_BIT);VkClearColorValue black{{0,0,0,1}};VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdClearColorImage(command,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&black,1,&range);
            VkMemoryBarrier order{VK_STRUCTURE_TYPE_MEMORY_BARRIER};order.srcAccessMask=order.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,1,&order,0,nullptr,0,nullptr);
            auto rect=psxDisplayRect(int(extent.width),int(extent.height),w,h,outputAspect,outputStretch,outputInteger,outputWindow);
            bool usedShader=drawShader(picture,w,h,drawTarget(index),rect);
            if(!usedShader){VkImageBlit blit{};blit.srcSubresource=blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.srcOffsets[1]={w,h,1};blit.dstOffsets[0]={rect.x,rect.y,0};blit.dstOffsets[1]={rect.x+rect.w,rect.y+rect.h,1};vkCmdBlitImage(command,picture,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&blit,frameGenFilter&&linear?VK_FILTER_LINEAR:VK_FILTER_NEAREST);}
            frameGen.restore(command,picture);finishTarget(index);submit(true,finished);
            VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};p.waitSemaphoreCount=1;p.pWaitSemaphores=&finished;p.swapchainCount=1;p.pSwapchains=&chain;p.pImageIndices=&index;
            if(shadersTouched)armsx_shader_vk_queue_lock();r=presentImage(&p);if(shadersTouched)armsx_shader_vk_queue_unlock();
            if(!finishPresent(r,"Present generated frame"))continue;
            frameGenShown=true;displayedBlack=false;lastDisplayedShader=usedShader;previousJavaToken=0;if(generated)generatedFrames++;return true;
        }
        return false;
    }
    bool supportsShared()const{return sharedSupported;}
    bool supportsSharedAsync()const{return sharedAsync;}
    bool presentShared(JNIEnv* env,jobject target,AHardwareBuffer* buffer,int w,int h,bool filter,int readyFd){struct OwnedFd{int value;~OwnedFd(){if(value>=0)close(value);}} ready{readyFd};for(int attempt=0;attempt<2;attempt++)if(presentSharedOnce(env,target,buffer,w,h,filter,ready.value))return true;return false;}
    bool presentSharedOnce(JNIEnv* env,jobject target,AHardwareBuffer* buffer,int w,int h,bool filter,int& readyFd){
        takeOptions();previousJavaToken=0;waitFence("Shared display fence");importShared(buffer,w,h);
        if(captureMode&&prepareFrameGen(w,h)){VkSemaphore producer=VK_NULL_HANDLE;if(readyFd>=0){VkImportSemaphoreFdInfoKHR imported{VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR};imported.semaphore=producerReady;imported.flags=VK_SEMAPHORE_IMPORT_TEMPORARY_BIT;imported.handleType=VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;imported.fd=readyFd;checked(importReadyFd(device,&imported),"Import shared capture fence");readyFd=-1;producer=producerReady;}
            beginAfterFence();sharedBarrier(true);frameGen.recordCapture(command,sharedImage,captureMode==2);fgLog.captured(captureMode==2);sharedBarrier(false);submitCapture(producer);captured(filter);return true;}
        ANativeWindow* requested=ANativeWindow_fromSurface(env,target);if(!requested)return false;
        if(requested!=window){detach();window=requested;VkAndroidSurfaceCreateInfoKHR s{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};s.window=window;checked(vkCreateAndroidSurfaceKHR(instance,&s,nullptr,&surface),"Create shared presentation surface");VkBool32 supported=VK_FALSE;checked(vkGetPhysicalDeviceSurfaceSupportKHR(physical,family,surface,&supported),"Shared presentation support");if(!supported)throw std::runtime_error("Shared presentation queue unavailable");}else ANativeWindow_release(requested);
        if(!chain)createChain();uint32_t index=0;VkResult r=acquireImage(&index);if(r==VK_ERROR_OUT_OF_DATE_KHR){dropChain();return false;}if(r!=VK_SUBOPTIMAL_KHR)checked(r,"Acquire shared presentation image");
        if(hdFinished.empty()){hdFinished.resize(images.size(),VK_NULL_HANDLE);VkSemaphoreCreateInfo info{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};for(auto& semaphore:hdFinished)checked(vkCreateSemaphore(device,&info,nullptr,&semaphore),"Shared presentation semaphore");}VkSemaphore finished=hdFinished[index];
        VkSemaphore producer=VK_NULL_HANDLE;if(readyFd>=0){VkImportSemaphoreFdInfoKHR imported{VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR};imported.semaphore=producerReady;imported.flags=VK_SEMAPHORE_IMPORT_TEMPORARY_BIT;imported.handleType=VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;imported.fd=readyFd;checked(importReadyFd(device,&imported),"Import shared producer fence");readyFd=-1;producer=producerReady;}
        beginAfterFence();sharedBarrier(true);imageBarrier(drawTarget(index),VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,VK_ACCESS_TRANSFER_WRITE_BIT);VkClearColorValue black{{0,0,0,1}};VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};vkCmdClearColorImage(command,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&black,1,&range);
        VkMemoryBarrier order{VK_STRUCTURE_TYPE_MEMORY_BARRIER};order.srcAccessMask=order.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,1,&order,0,nullptr,0,nullptr);
        auto rect=psxDisplayRect(int(extent.width),int(extent.height),w,h,outputAspect,outputStretch,outputInteger,outputWindow);int dw=rect.w,dh=rect.h,x=rect.x,y=rect.y;VkImageBlit blit{};blit.srcSubresource=blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};blit.srcOffsets[1]={w,h,1};blit.dstOffsets[0]={x,y,0};blit.dstOffsets[1]={x+dw,y+dh,1};bool usedShader=drawShader(sharedImage,w,h,drawTarget(index),rect);if(!usedShader)vkCmdBlitImage(command,sharedImage,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,drawTarget(index),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&blit,filter&&linear?VK_FILTER_LINEAR:VK_FILTER_NEAREST);
        sharedBarrier(false);finishTarget(index);submit(true,finished,producer);
        VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};p.waitSemaphoreCount=1;p.pWaitSemaphores=&finished;p.swapchainCount=1;p.pSwapchains=&chain;p.pImageIndices=&index;if(shadersTouched)armsx_shader_vk_queue_lock();r=presentImage(&p);if(shadersTouched)armsx_shader_vk_queue_unlock();
        // The next call waits this fence; ping-pong allocations let GL render concurrently.
        bool accepted=finishPresent(r,"Present shared image");if(accepted){lastDisplayedShader=usedShader;displayedBlack=false;frameGenShown=false;directImage=VK_NULL_HANDLE;lastInputShared=true;lastInputValid=true;lastW=w;lastH=h;}return accepted;
    }
    void statistics(jlong* values)const{values[0]=presented.load();values[1]=reused.load();values[2]=javaUploadBytes.load();values[3]=chainBuilds.load();values[4]=suboptimalPresents.load();values[5]=outdatedPresents.load();values[6]=stagingBytes.load();values[7]=stagingAllocated.load();values[8]=stagingAllocations.load();}
    void verify(JNIEnv* env){
        for(bool javaPath:{false,true})for(auto dimensions:{std::pair<int,int>{32,24},{320,240},{17,31}}){
            int w=dimensions.first,h=dimensions.second;std::vector<jint> pixels(w*h);
            for(size_t i=0;i<pixels.size();i++)pixels[i]=int(uint32_t(i*7919)^0xa57129c3u);
            waitFence("Verify upload fence");
            if(javaPath){jintArray array=env->NewIntArray(w*h);if(!array)throw std::runtime_error("Java upload fixture allocation");env->SetIntArrayRegion(array,0,w*h,pixels.data());uploadJava(env,array,w,h);env->DeleteLocalRef(array);if(env->ExceptionCheck())throw std::runtime_error("Java upload fixture failed");}
            else upload(pixels.data(),w,h);
            beginAfterFence();copyUpload();VkBufferImageCopy copy{};copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};copy.imageExtent={uint32_t(w),uint32_t(h),1};vkCmdCopyImageToBuffer(command,source,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,staging,1,&copy);VkMemoryBarrier b{VK_STRUCTURE_TYPE_MEMORY_BARRIER};b.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;b.dstAccessMask=VK_ACCESS_HOST_READ_BIT;vkCmdPipelineBarrier(command,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,0,1,&b,0,nullptr,0,nullptr);submit(false);waitFence("Verify display transfer");
            auto* out=static_cast<uint32_t*>(mapped);for(size_t i=0;i<pixels.size();i++){uint32_t v=uint32_t(pixels[i]),expected=(v&0xff00ff00u)|((v&255)<<16)|((v>>16)&255);if(out[i]!=expected)throw std::runtime_error("Vulkan source image readback differs");}
        }
    }
};
void failure(JNIEnv* e,const std::exception& error){e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),error.what());}
}
static std::string javaText(JNIEnv* e,jstring s){if(!s)return{};const char* chars=e->GetStringUTFChars(s,nullptr);std::string text=chars?chars:"";if(chars)e->ReleaseStringUTFChars(s,chars);return text;}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_setCustomDriverNative(JNIEnv* e,jclass,jstring directory,jstring library,jstring redirect,jstring hooks){psxvk_set_driver(javaText(e,directory).c_str(),javaText(e,library).c_str(),javaText(e,redirect).c_str(),javaText(e,hooks).c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_dev_psxlab_core_VulkanPresenter_driverStatusNative(JNIEnv* e,jclass){return e->NewStringUTF(psxvk_status());}
extern "C" JNIEXPORT jlong JNICALL Java_dev_psxlab_core_VulkanPresenter_create(JNIEnv* e,jclass,jint capacity){try{return reinterpret_cast<jlong>(new Output(capacity));}catch(const std::exception& x){failure(e,x);return 0;}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_destroy(JNIEnv*,jclass,jlong h){delete reinterpret_cast<Output*>(h);}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_VulkanPresenter_presentNative(JNIEnv* e,jclass,jlong handle,jobject surface,jintArray data,jint w,jint h,jboolean filter,jlong token){try{if(w<1||w>5120||h<1||h>2560||e->GetArrayLength(data)!=w*h)throw std::runtime_error("Invalid Vulkan frame");return reinterpret_cast<Output*>(handle)->present(e,surface,nullptr,w,h,filter,false,data,token);}catch(const std::exception& x){failure(e,x);return false;}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_statisticsNative(JNIEnv* e,jclass,jlong handle,jlongArray out){if(e->GetArrayLength(out)!=9){e->ThrowNew(e->FindClass("java/lang/IllegalArgumentException"),"Vulkan statistics length");return;}jlong values[9];reinterpret_cast<Output*>(handle)->statistics(values);e->SetLongArrayRegion(out,0,9,values);}
extern "C" JNIEXPORT jstring JNICALL Java_dev_psxlab_core_VulkanPresenter_verifyNative(JNIEnv* e,jclass){try{Output output;output.verify(e);std::string text="Vulkan native/Java staging upload/readback: six fixtures with source resizing match on "+output.name+".\n";return e->NewStringUTF(text.c_str());}catch(const std::exception& x){failure(e,x);return nullptr;}}

bool psxVulkanPresentRgba(JNIEnv* env,jlong handle,jobject surface,const uint32_t* pixels,int w,int h,bool filter){return reinterpret_cast<Output*>(handle)->present(env,surface,reinterpret_cast<const jint*>(pixels),w,h,filter,true);}

bool psxVulkanSharedSupported(jlong handle){return reinterpret_cast<Output*>(handle)->supportsShared();}
bool psxVulkanPresentShared(JNIEnv* env,jlong handle,jobject surface,AHardwareBuffer* buffer,int w,int h,bool filter,int readyFd){return reinterpret_cast<Output*>(handle)->presentShared(env,surface,buffer,w,h,filter,readyFd);}
bool psxVulkanSharedAsyncSupported(jlong handle){return reinterpret_cast<Output*>(handle)->supportsSharedAsync();}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_configureWindowNative(JNIEnv*,jclass,jlong h,jfloat x,jfloat y,jfloat w,jfloat height){reinterpret_cast<Output*>(h)->configureWindow(x,y,w,height);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_configureDisplayNative(JNIEnv*,jclass,jlong h,jfloat aspect,jboolean stretch,jboolean integerScale){reinterpret_cast<Output*>(h)->configureDisplay(aspect,stretch,integerScale);}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_requestCaptureNative(JNIEnv*,jclass,jlong handle,jboolean estimate,jboolean reset){reinterpret_cast<Output*>(handle)->requestCapture(estimate,reset);}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_VulkanPresenter_finishCaptureNative(JNIEnv*,jclass,jlong handle){return reinterpret_cast<Output*>(handle)->finishCapture();}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_VulkanPresenter_presentGeneratedNative(JNIEnv* e,jclass,jlong handle,jobject surface,jfloat t){try{return reinterpret_cast<Output*>(handle)->presentFrameGen(e,surface,t);}catch(const std::exception& x){failure(e,x);return false;}}
extern "C" JNIEXPORT jstring JNICALL Java_dev_psxlab_core_VulkanPresenter_frameGenerationErrorNative(JNIEnv* e,jclass,jlong handle){return e->NewStringUTF(reinterpret_cast<Output*>(handle)->frameGenFailure().c_str());}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_VulkanPresenter_presentExtraNative(JNIEnv* e,jclass,jlong handle,jobject surface,jboolean black){try{return reinterpret_cast<Output*>(handle)->presentStored(e,surface,black);}catch(const std::exception& x){failure(e,x);return false;}}
bool psxVulkanNeedsPresent(jlong handle){return reinterpret_cast<Output*>(handle)->needsPresent();}
void psxVulkanNativeDimensions(jlong handle,int w,int h){reinterpret_cast<Output*>(handle)->nativeDimensions(w,h);}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_VulkanPresenter_setProfilingNative(JNIEnv*,jclass,jlong handle,jboolean enabled){reinterpret_cast<Output*>(handle)->profile(enabled);}
extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_VulkanPresenter_timingsNative(JNIEnv* env,jclass,jlong handle){return reinterpret_cast<Output*>(handle)->timings(env);}

PsxVulkanContext psxVulkanGpuContext(jlong output){return reinterpret_cast<Output*>(output)->gpuContext();}
bool psxVulkanPresentImage(JNIEnv* env,jlong output,jobject surface,VkImage image,int width,int height,bool filter,jlong token){return reinterpret_cast<Output*>(output)->presentDirect(env,surface,image,width,height,filter,token);}
void psxVulkanForgetImage(jlong output,VkImage image){reinterpret_cast<Output*>(output)->forgetImage(image);}
