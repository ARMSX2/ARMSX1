#pragma once
// Side-by-side 3D on the Vulkan display. Records into the caller's command buffer, whose previous
// submission has finished, so images and the staging buffer may be replaced or rewritten here.
#include <vulkan/vulkan.h>
#include <stdexcept>
#include <string>
#include "stereo_output.h"
#include "stereo_spirv.h"

namespace psxstereo {
class VkStereo {
    struct Image{VkImage image=VK_NULL_HANDLE;VkDeviceMemory memory=VK_NULL_HANDLE;VkImageView view=VK_NULL_HANDLE;int w=0,h=0;bool fresh=true;};
    struct Push{int32_t rect[4],info[4];float range[4];};
    VkPhysicalDevice physical=VK_NULL_HANDLE;VkDevice device=VK_NULL_HANDLE;
    VkDescriptorSetLayout setLayout=VK_NULL_HANDLE;VkPipelineLayout layout=VK_NULL_HANDLE;VkPipeline pipeline=VK_NULL_HANDLE;VkDescriptorPool pool=VK_NULL_HANDLE;VkDescriptorSet set=VK_NULL_HANDLE;VkSampler sampler=VK_NULL_HANDLE;
    Image picture,shift,result;VkBuffer staging=VK_NULL_HANDLE;VkDeviceMemory stagingMemory=VK_NULL_HANDLE;void* mapped=nullptr;
    static constexpr VkDeviceSize STAGING=1024*512;
    static void checked(VkResult r,const char* what){if(r!=VK_SUCCESS)throw std::runtime_error(std::string(what)+" (Vulkan "+std::to_string(r)+")");}
    uint32_t memoryType(uint32_t bits,VkMemoryPropertyFlags flags)const{VkPhysicalDeviceMemoryProperties p{};vkGetPhysicalDeviceMemoryProperties(physical,&p);for(uint32_t i=0;i<p.memoryTypeCount;i++)if((bits&(1u<<i))&&(p.memoryTypes[i].propertyFlags&flags)==flags)return i;throw std::runtime_error("3D output memory type unavailable");}
    static void barrier(VkCommandBuffer cmd){VkMemoryBarrier b{VK_STRUCTURE_TYPE_MEMORY_BARRIER};b.srcAccessMask=VK_ACCESS_MEMORY_WRITE_BIT;b.dstAccessMask=VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT;vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,1,&b,0,nullptr,0,nullptr);}
    static void general(VkCommandBuffer cmd,Image& image){
        if(!image.fresh)return;image.fresh=false;
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};b.dstAccessMask=VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT;b.oldLayout=VK_IMAGE_LAYOUT_UNDEFINED;b.newLayout=VK_IMAGE_LAYOUT_GENERAL;b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;b.image=image.image;b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,0,nullptr,0,nullptr,1,&b);
    }
    void drop(Image& i){if(i.view)vkDestroyImageView(device,i.view,nullptr);if(i.image)vkDestroyImage(device,i.image,nullptr);if(i.memory)vkFreeMemory(device,i.memory,nullptr);i=Image{};}
    bool ensure(Image& i,VkFormat format,int w,int h,VkImageUsageFlags usage){
        if(i.image&&i.w==w&&i.h==h)return false;
        drop(i);
        VkImageCreateInfo info{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};info.imageType=VK_IMAGE_TYPE_2D;info.format=format;info.extent={uint32_t(w),uint32_t(h),1};info.mipLevels=info.arrayLayers=1;info.samples=VK_SAMPLE_COUNT_1_BIT;info.tiling=VK_IMAGE_TILING_OPTIMAL;info.usage=usage;info.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        checked(vkCreateImage(device,&info,nullptr,&i.image),"3D output image");VkMemoryRequirements r{};vkGetImageMemoryRequirements(device,i.image,&r);
        VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};a.allocationSize=r.size;a.memoryTypeIndex=memoryType(r.memoryTypeBits,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);checked(vkAllocateMemory(device,&a,nullptr,&i.memory),"3D output image memory");checked(vkBindImageMemory(device,i.image,i.memory,0),"Bind 3D output image");
        VkImageViewCreateInfo v{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};v.image=i.image;v.viewType=VK_IMAGE_VIEW_TYPE_2D;v.format=format;v.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};checked(vkCreateImageView(device,&v,nullptr,&i.view),"3D output image view");
        i.w=w;i.h=h;return true;
    }
    void create(){
        VkDescriptorSetLayoutBinding bindings[3]{};for(uint32_t i=0;i<3;i++){bindings[i].binding=i;bindings[i].descriptorCount=1;bindings[i].stageFlags=VK_SHADER_STAGE_COMPUTE_BIT;bindings[i].descriptorType=i<2?VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER:VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;}
        VkDescriptorSetLayoutCreateInfo s{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};s.bindingCount=3;s.pBindings=bindings;checked(vkCreateDescriptorSetLayout(device,&s,nullptr,&setLayout),"3D output set layout");
        VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof(Push)};VkPipelineLayoutCreateInfo l{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};l.setLayoutCount=1;l.pSetLayouts=&setLayout;l.pushConstantRangeCount=1;l.pPushConstantRanges=&range;checked(vkCreatePipelineLayout(device,&l,nullptr,&layout),"3D output pipeline layout");
        VkShaderModuleCreateInfo m{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};m.codeSize=sizeof(kStereoSpirv);m.pCode=kStereoSpirv;VkShaderModule module=VK_NULL_HANDLE;checked(vkCreateShaderModule(device,&m,nullptr,&module),"3D output shader");
        VkComputePipelineCreateInfo p{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};p.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};p.stage.stage=VK_SHADER_STAGE_COMPUTE_BIT;p.stage.module=module;p.stage.pName="main";p.layout=layout;VkResult made=vkCreateComputePipelines(device,VK_NULL_HANDLE,1,&p,nullptr,&pipeline);vkDestroyShaderModule(device,module,nullptr);checked(made,"3D output pipeline");
        VkDescriptorPoolSize sizes[2]={{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,2},{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,1}};VkDescriptorPoolCreateInfo d{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};d.maxSets=1;d.poolSizeCount=2;d.pPoolSizes=sizes;checked(vkCreateDescriptorPool(device,&d,nullptr,&pool),"3D output descriptor pool");
        VkDescriptorSetAllocateInfo a{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};a.descriptorPool=pool;a.descriptorSetCount=1;a.pSetLayouts=&setLayout;checked(vkAllocateDescriptorSets(device,&a,&set),"3D output descriptor set");
        VkSamplerCreateInfo f{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};f.magFilter=f.minFilter=VK_FILTER_LINEAR;f.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;f.addressModeU=f.addressModeV=f.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;checked(vkCreateSampler(device,&f,nullptr,&sampler),"3D output sampler");
        VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};b.size=STAGING;b.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT;b.sharingMode=VK_SHARING_MODE_EXCLUSIVE;checked(vkCreateBuffer(device,&b,nullptr,&staging),"3D output upload buffer");VkMemoryRequirements r{};vkGetBufferMemoryRequirements(device,staging,&r);
        VkMemoryAllocateInfo g{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};g.allocationSize=r.size;g.memoryTypeIndex=memoryType(r.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);checked(vkAllocateMemory(device,&g,nullptr,&stagingMemory),"3D output upload memory");checked(vkBindBufferMemory(device,staging,stagingMemory,0),"Bind 3D output upload memory");checked(vkMapMemory(device,stagingMemory,0,VK_WHOLE_SIZE,0,&mapped),"Map 3D output upload memory");
    }
public:
    ~VkStereo(){destroy();}
    void destroy(){
        if(!device)return;
        drop(picture);drop(shift);drop(result);
        if(mapped)vkUnmapMemory(device,stagingMemory);if(staging)vkDestroyBuffer(device,staging,nullptr);if(stagingMemory)vkFreeMemory(device,stagingMemory,nullptr);
        if(pipeline)vkDestroyPipeline(device,pipeline,nullptr);if(layout)vkDestroyPipelineLayout(device,layout,nullptr);if(setLayout)vkDestroyDescriptorSetLayout(device,setLayout,nullptr);if(pool)vkDestroyDescriptorPool(device,pool,nullptr);if(sampler)vkDestroySampler(device,sampler,nullptr);
        mapped=nullptr;staging=VK_NULL_HANDLE;stagingMemory=VK_NULL_HANDLE;pipeline=VK_NULL_HANDLE;layout=VK_NULL_HANDLE;setLayout=VK_NULL_HANDLE;pool=VK_NULL_HANDLE;set=VK_NULL_HANDLE;sampler=VK_NULL_HANDLE;device=VK_NULL_HANDLE;
    }
    /** Everything that can fail happens here, before any command is recorded. */
    void prepare(VkPhysicalDevice p,VkDevice d,int w,int h,int mapW,int mapH,int outW,int outH){
        if(device!=d){destroy();physical=p;device=d;create();}
        bool changed=ensure(picture,VK_FORMAT_R8G8B8A8_UNORM,w,h,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT);
        changed|=ensure(shift,VK_FORMAT_R8_UNORM,mapW,mapH,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT);
        changed|=ensure(result,VK_FORMAT_R8G8B8A8_UNORM,outW,outH,VK_IMAGE_USAGE_STORAGE_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        if(!changed)return;
        VkDescriptorImageInfo images[3]={{sampler,picture.view,VK_IMAGE_LAYOUT_GENERAL},{sampler,shift.view,VK_IMAGE_LAYOUT_GENERAL},{VK_NULL_HANDLE,result.view,VK_IMAGE_LAYOUT_GENERAL}};
        VkWriteDescriptorSet writes[3]{};for(uint32_t i=0;i<3;i++){writes[i]={VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};writes[i].dstSet=set;writes[i].dstBinding=i;writes[i].descriptorCount=1;writes[i].descriptorType=i<2?VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER:VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;writes[i].pImageInfo=&images[i];}
        vkUpdateDescriptorSets(device,3,writes,0,nullptr);
    }
    /** `input` is in TRANSFER_SRC_OPTIMAL and `target` in TRANSFER_DST_OPTIMAL, both before and after. */
    void record(VkCommandBuffer cmd,VkImage input,VkImage target,const Map& map,const Eyes& eyes){
        general(cmd,picture);general(cmd,shift);general(cmd,result);
        VkImageBlit in{};in.srcSubresource=in.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};in.srcOffsets[1]=in.dstOffsets[1]={picture.w,picture.h,1};
        vkCmdBlitImage(cmd,input,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,picture.image,VK_IMAGE_LAYOUT_GENERAL,1,&in,VK_FILTER_NEAREST);
        size_t bytes=size_t(shift.w)*shift.h;if(map.shift.size()==bytes&&bytes<=STAGING)std::memcpy(mapped,map.shift.data(),bytes);else std::memset(mapped,0,std::min<size_t>(bytes,STAGING));
        VkBufferImageCopy up{};up.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};up.imageExtent={uint32_t(shift.w),uint32_t(shift.h),1};vkCmdCopyBufferToImage(cmd,staging,shift.image,VK_IMAGE_LAYOUT_GENERAL,1,&up);
        barrier(cmd);
        // About two samples per pixel of the shift map across the range each eye searches.
        float reach=(map.furthest-map.nearest)*0.5f*shift.w;int steps=map.flat?0:std::clamp(int(std::ceil(reach*2)),4,32);
        Push push{{eyes.rect.x,eyes.rect.y,eyes.rect.w,eyes.rect.h},{eyes.offset,steps,0,0},{map.lo,map.hi,map.nearest,map.furthest}};
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipeline);vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,1,&set,0,nullptr);vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof(push),&push);
        vkCmdDispatch(cmd,uint32_t(result.w+7)/8,uint32_t(result.h+7)/8,1);barrier(cmd);
        VkImageBlit out{};out.srcSubresource=out.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};out.srcOffsets[1]=out.dstOffsets[1]={result.w,result.h,1};
        vkCmdBlitImage(cmd,result.image,VK_IMAGE_LAYOUT_GENERAL,target,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&out,VK_FILTER_NEAREST);
    }
};
}
