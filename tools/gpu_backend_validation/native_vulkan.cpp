// Run the production Vulkan renderer against the independent scalar rasterizer.
// No Android device or display surface is used by this executable.
#include "vulkan_gpu.h"
#include "gpu_primitives.h"
#include <cassert>
#include <cstdio>
#include <random>
#include <string>

namespace {
unsigned validationErrors=0;
VKAPI_ATTR VkBool32 VKAPI_CALL validation(VkDebugUtilsMessageSeverityFlagBitsEXT severity,VkDebugUtilsMessageTypeFlagsEXT,const VkDebugUtilsMessengerCallbackDataEXT* data,void*){if(severity&VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)validationErrors++;std::fprintf(stderr,"VULKAN VALIDATION: %s\n",data->pMessage);return VK_FALSE;}
void checked(VkResult result){static unsigned check=0;check++;if(result!=VK_SUCCESS)throw std::runtime_error("Vulkan test error "+std::to_string(result)+" at check "+std::to_string(check));}
struct Device {
    VkInstance instance=VK_NULL_HANDLE;VkDevice device=VK_NULL_HANDLE;PsxVulkanContext context;
    VkDebugUtilsMessengerEXT messenger=VK_NULL_HANDLE;
    Device(){
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};app.pApplicationName="ArmSX1 native GPU validation";app.apiVersion=VK_API_VERSION_1_0;
        bool validate=std::getenv("ARMSX_GPU_VALIDATION")!=nullptr;const char* layer="VK_LAYER_KHRONOS_validation";const char* extensions[]={VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME,VK_EXT_DEBUG_UTILS_EXTENSION_NAME,VK_EXT_VALIDATION_FEATURES_EXTENSION_NAME};VkInstanceCreateInfo create{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};create.pApplicationInfo=&app;create.enabledExtensionCount=validate?3:1;create.ppEnabledExtensionNames=extensions;
        VkValidationFeatureEnableEXT synchronization=VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT;VkValidationFeaturesEXT checks{VK_STRUCTURE_TYPE_VALIDATION_FEATURES_EXT};checks.enabledValidationFeatureCount=1;checks.pEnabledValidationFeatures=&synchronization;
        VkDebugUtilsMessengerCreateInfoEXT debug{VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT};debug.messageSeverity=VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT|VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;debug.messageType=VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT|VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT|VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;debug.pfnUserCallback=validation;
        if(validate){checks.pNext=&debug;create.pNext=&checks;create.enabledLayerCount=1;create.ppEnabledLayerNames=&layer;}checked(vkCreateInstance(&create,nullptr,&instance));
        if(validate){auto make=reinterpret_cast<PFN_vkCreateDebugUtilsMessengerEXT>(vkGetInstanceProcAddr(instance,"vkCreateDebugUtilsMessengerEXT"));checked(make(instance,&debug,nullptr,&messenger));}
        uint32_t count=0;checked(vkEnumeratePhysicalDevices(instance,&count,nullptr));std::vector<VkPhysicalDevice> devices(count);checked(vkEnumeratePhysicalDevices(instance,&count,devices.data()));
        for(auto physical:devices){uint32_t families=0;vkGetPhysicalDeviceQueueFamilyProperties(physical,&families,nullptr);std::vector<VkQueueFamilyProperties> properties(families);vkGetPhysicalDeviceQueueFamilyProperties(physical,&families,properties.data());for(unsigned i=0;i<families;i++)if((properties[i].queueFlags&(VK_QUEUE_GRAPHICS_BIT|VK_QUEUE_COMPUTE_BIT))==(VK_QUEUE_GRAPHICS_BIT|VK_QUEUE_COMPUTE_BIT)){context.physical=physical;context.family=i;break;}if(context.physical)break;}
        if(!context.physical)throw std::runtime_error("No Vulkan test device");float priority=1;VkDeviceQueueCreateInfo queue{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};queue.queueFamilyIndex=context.family;queue.queueCount=1;queue.pQueuePriorities=&priority;VkDeviceCreateInfo info{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};info.queueCreateInfoCount=1;info.pQueueCreateInfos=&queue;
        uint32_t extensionCount=0;checked(vkEnumerateDeviceExtensionProperties(context.physical,nullptr,&extensionCount,nullptr));std::vector<VkExtensionProperties> deviceExtensions(extensionCount);checked(vkEnumerateDeviceExtensionProperties(context.physical,nullptr,&extensionCount,deviceExtensions.data()));const char* orderedExtension=nullptr;for(const auto& extension:deviceExtensions)if(std::string(extension.extensionName)==VK_EXT_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME||std::string(extension.extensionName)==VK_ARM_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_EXTENSION_NAME)orderedExtension=extension.extensionName;
        VkPhysicalDeviceRasterizationOrderAttachmentAccessFeaturesEXT ordered{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_RASTERIZATION_ORDER_ATTACHMENT_ACCESS_FEATURES_EXT};
        if(orderedExtension){auto query=reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2KHR>(vkGetInstanceProcAddr(instance,"vkGetPhysicalDeviceFeatures2KHR"));if(query){VkPhysicalDeviceFeatures2 features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};features.pNext=&ordered;query(context.physical,&features);context.orderedColor=ordered.rasterizationOrderColorAttachmentAccess;if(context.orderedColor){ordered.rasterizationOrderDepthAttachmentAccess=ordered.rasterizationOrderStencilAttachmentAccess=VK_FALSE;info.pNext=&ordered;info.enabledExtensionCount=1;info.ppEnabledExtensionNames=&orderedExtension;}}}
        checked(vkCreateDevice(context.physical,&info,nullptr,&device));context.device=device;vkGetDeviceQueue(device,context.family,0,&context.queue);std::printf("Ordered color attachments: %s\n",context.orderedColor?"supported":"unavailable (fallback exercised)");
    }
    ~Device(){if(device)vkDestroyDevice(device,nullptr);if(messenger){auto destroy=reinterpret_cast<PFN_vkDestroyDebugUtilsMessengerEXT>(vkGetInstanceProcAddr(instance,"vkDestroyDebugUtilsMessengerEXT"));destroy(instance,messenger,nullptr);}if(instance)vkDestroyInstance(instance,nullptr);}
};
void compare(NativeVulkanGpu& gpu,const std::vector<int>& expected,const std::string& label){std::vector<int> actual(expected.size());gpu.read(actual.data());for(size_t i=0;i<actual.size();i++)if(actual[i]!=expected[i])throw std::runtime_error(label+" VRAM mismatch at "+std::to_string(i)+": "+std::to_string(actual[i])+" expected "+std::to_string(expected[i]));}
void draw(NativeVulkanGpu& gpu,Raster& reference,const std::vector<int>& packet,const int* env){std::vector<int> words;words.push_back(int(packet.size()));words.insert(words.end(),packet.begin(),packet.end());words.insert(words.end(),env,env+7);gpu.batch(words.data(),words.size());int op=uint32_t(packet[0])>>24;reference.e=env;if(op<0x40)reference.polygon(packet.data(),op);else if(op<0x60)reference.line(packet.data(),op);else reference.rectangle(packet.data(),op);}
void footprints(){
    int env[7]={0,256,0,0,1023|(511<<10),0,0};
    Primitive example=GpuPrimitiveBuilder::triangle(Vertex(0,0,200),Vertex(100,0,240),Vertex(100<<16,0,240),0x25,0,env);
    for(bool enhanced:{false,true}){auto range=GpuPrimitiveBuilder::textureReads(example,enhanced);assert(!GpuPrimitiveBuilder::feedback(example,range));}
    std::mt19937 random(0x544558);unsigned checkedSamples=0;
    for(unsigned fixture=0;fixture<6000;fixture++){
        int environment[7]={0,int((random()%3)<<7),int(random()&0xfffff),0,127|(127<<10),0,0};
        auto vertex=[&](){return Vertex(int(random()%128)|(int(random()%128)<<16),0,int(random()&65535));};
        Primitive p=GpuPrimitiveBuilder::triangle(vertex(),vertex(),vertex(),0x25,int(random()&0x7fff),environment);if(!p.bounds().valid())continue;
        int scale=1+random()%5;auto ranges=GpuPrimitiveBuilder::textureReads(p,scale>1);
        for(unsigned sample=0;sample<160;sample++){
            int x=p.q[4]*scale+random()%((p.q[6]-p.q[4]+1)*scale),y=p.q[5]*scale+random()%((p.q[7]-p.q[5]+1)*scale);bool inside=true;
            for(int e=0;e<3;e++){int at=16+e*4;i64 edge=i64(p.q[at])*scale+i64(p.q[at+1])*(x-p.q[4]*scale)+i64(p.q[at+2])*(y-p.q[5]*scale);inside&=edge>0||(edge==0&&p.q[at+3]);}if(!inside)continue;
            int uv[2];for(int component=3;component<5;component++){
                i64 fixed=i64(p.q[28+component])+i64(p.q[33+component])*(x/scale-p.q[4])+i64(p.q[38+component])*(y/scale-p.q[5]);
                fixed+=(p.q[33+component]/scale)*(x%scale)+(p.q[33+component]%scale)*(x%scale)/scale+(p.q[38+component]/scale)*(y%scale)+(p.q[38+component]%scale)*(y%scale)/scale;
                int mask=((p.q[10]>>(component==3?0:5))&31)*8,offset=((p.q[10]>>(component==3?10:15))&31)*8&mask;uv[component-3]=((int(fixed>>16)&255)&~mask)|offset;
            }
            int depth=(p.q[9]>>7)&3,shift=depth>=2?0:depth==1?1:2,tx=(((p.q[9]&15)*64)+(uv[0]>>shift))&1023,ty=((((p.q[9]>>4)&1)*256)+uv[1])&511;bool covered=false;for(const Rect& range:ranges)covered|=tx>=range.x0&&tx<=range.x1&&ty>=range.y0&&ty<=range.y1;assert(covered);checkedSamples++;
        }
    }
    std::printf("Texture footprints: false-feedback regression and %u covered native/HD samples passed.\n",checkedSamples);
}
void raster(Device& device,int scale){
    auto context=device.context;context.orderedColor=false; // Exercise the extension-free compute compatibility rules too.
    NativeVulkanGpu gpu(context,scale);std::puts(gpu.description().c_str());std::vector<int> expected(1024*512);std::mt19937 random(0x505358);for(auto& pixel:expected)pixel=random()&65535;gpu.set(expected.data());Raster reference{expected.data(),nullptr};
    constexpr int ops[]={0x20,0x22,0x24,0x25,0x26,0x28,0x2c,0x30,0x34,0x38,0x3c,0x40,0x42,0x50,0x52,0x60,0x62,0x64,0x65,0x66,0x68,0x6c,0x70,0x74,0x78,0x7c};
    unsigned fixtures=0;
    for(int depth=0;depth<3;depth++)for(int mode=0;mode<4;mode++)for(int op:ops){
        // Keep source textures/CLUTs outside the destination for the live-RAM scalar
        // oracle. True feedback is tested separately against the hardware snapshot contract.
        int env[]={0,8|(depth<<7)|(mode<<5)|512,int(random()&0xfffff),0,127|(127<<10),0,int(fixtures%4)};
        std::vector<int> packet;packet.push_back(int(uint32_t(op)<<24)|(random()&0xffffff));int count=op<0x40?((op&8)?4:3):op<0x60?2:1;int xy[]={8|(12<<16),100|(18<<16),20|(104<<16),110|(112<<16)};
        for(int i=0;i<count;i++){if(i&&(op&16))packet.push_back(random()&0xffffff);packet.push_back(xy[i]);if((op<0x40||op>=0x60)&&(op&4))packet.push_back((random()&65535)|((400<<6)<<16));}if(op>=0x60&&!(op&24))packet.push_back(32|(24<<16));
        draw(gpu,reference,packet,env);compare(gpu,expected,"op "+std::to_string(op)+" fixture "+std::to_string(fixtures++));
    }
    int env[]={0,0,0,0,1023|(511<<10),0,0};
    // More than three stream capacities: live command storage must never be overwritten.
    for(int n=0;n<14000;n++)draw(gpu,reference,{int(0x60000000u|(n*123457u&0xffffff)),(n*13&255)|((n*7&127)<<16),4|(4<<16)},env);
    compare(gpu,expected,"stream-slot wrap and pending draw order");
    std::array<int,512> words{};for(int& word:words)word=random();gpu.upload(words.data(),words.size(),3,1000,510,37,1050,1);
    for(int i=0;i<1024;i++){int index=3+i,at=((510+index/37)&511)*1024+((1000+index%37)&1023);expected[at]=(uint32_t(words[i/2])>>((i&1)*16)&65535)|32768;}compare(gpu,expected,"wrapped upload");
    for(int mask=0;mask<4;mask++)for(auto xy:std::array<std::array<int,4>,3>{{{{1000,510,1004,510}},{{32,500,32,506}},{{1000,510,1004,1}}}}){
        int sx=xy[0],sy=xy[1],dx=xy[2],dy=xy[3];gpu.copy(sx|(sy<<16),dx|(dy<<16),32|(8<<16),mask);
        for(int y=0;y<8;y++)for(int x=0;x<32;x++){int at=((dy+y)&511)*1024+((dx+x)&1023);if(!(mask&2)||!(expected[at]&32768))expected[at]=expected[((sy+y)&511)*1024+((sx+x)&1023)]|((mask&1)<<15);}compare(gpu,expected,"overlapping copy");
    }
    gpu.fill(0x00ff00,1009|(510<<16),31|(4<<16));for(int y=0;y<4;y++)for(int x=0;x<32;x++)expected[((510+y)&511)*1024+((1008+x)&1023)]=31<<5;compare(gpu,expected,"wrapped fill");
    for(int mode:{0,0x20000,0x40000,0x60000,0x10000,0x200000,0x220000,0x480000,0x680000,0x800000}){
        int state[]={mode,1007,510,17,179,3,8,0};int divider=(mode&0x10000)?7:((mode>>17)&3)==0?10:((mode>>17)&3)==1?8:((mode>>17)&3)==2?5:4;int width=(179-17)/divider,height=5*((mode&0x480000)==0x480000?2:1);std::vector<uint32_t> pixels(width*height*scale*scale);gpu.capture(state,pixels.data());
        for(int y=0;y<height;y++)for(int x=0;x<width;x++){uint32_t color=0xff000000u;int row=((510+y)&511)*1024;if(!(mode&0x800000)){if(!(mode&0x200000)){int v=expected[row+((1007+x)&1023)];unsigned r=v&31,g=(v>>5)&31,b=(v>>10)&31;color|=((r<<3)|(r>>2))<<16|((g<<3)|(g>>2))<<8|((b<<3)|(b>>2));}else{auto byte=[&](int at){return(expected[row+((at>>1)&1023)]>>((at&1)*8))&255;};int at=1007*2+x*3;color|=byte(at)<<16|byte(at+1)<<8|byte(at+2);}}
            // Canonical transfer regions retain identical pixels at every HD sample.
            if(mode&0x200000||scale==1)assert(pixels[y*scale*width*scale+x*scale]==color);
        }
    }
    // Independently known HD colors: opaque graphics, ordered blending, mask tests.
    std::fill(expected.begin(),expected.end(),0);gpu.set(expected.data());
    draw(gpu,reference,{int(0x600000ff),0,16|(16<<16)},env);
    draw(gpu,reference,{int(0x6200ff00),4|(4<<16),8|(8<<16)},env);
    int state[]={0,0,0,0,160,0,16,0};std::vector<uint32_t> pixels(16*16*scale*scale);gpu.capture(state,pixels.data());
    assert(pixels[0]==0xffff0000u);assert(pixels[(5*scale)*(16*scale)+5*scale]==0xff7b7b00u);
    int64_t counts[2];gpu.drawCounts(counts);assert(counts[0]>0);if(scale>1)assert(counts[1]>0);
    gpu.wait();std::printf("Native Vulkan %dx: %u raster fixtures, 14,000 streamed draws, transfers, scanout and HD pixels passed.\n",scale,fixtures);
}
void fastRaster(Device& device){
    if(!device.context.orderedColor){std::puts("Fast HD path unavailable: this device retains GLES for production HD rendering.");return;}
    NativeVulkanGpu gpu(device.context,3);assert(gpu.fastHd());std::puts(gpu.description().c_str());std::vector<int> expected(1024*512);Raster reference{expected.data(),nullptr};int env[]={0,0,0,0,1023|(511<<10),0,0};
    for(int i=0;i<14000;i++){env[1]=(i%4)<<5;env[6]=i%11==0?2:i%7==0?1:0;int op=i%3?0x60:0x62;draw(gpu,reference,{int(uint32_t(op)<<24|(i*123457u&0xffffff)),(i*13&255)|((i*7&127)<<16),4|(4<<16)},env);}
    compare(gpu,expected,"3x ordered blending and deferred native resolves");int64_t counts[2];gpu.drawCounts(counts);assert(counts[0]==0&&counts[1]>0&&counts[1]<16);
    std::printf("3x fast batching: 14,000 primitives, %lld HD draws, no duplicate native draws.\n",static_cast<long long>(counts[1]));
    std::fill(expected.begin(),expected.end(),0);for(int x=0;x<16;x++)expected[x]=x+1;for(int x=32;x<48;x++)expected[32*1024+x]=(x-31)<<5;gpu.set(expected.data());env[1]=0;env[6]=0;
    draw(gpu,reference,{int(0x2000ff00),16|(16<<16),20|(16<<16),16|(20<<16)},env);
    int state[]={0,0,0,0,480,0,48,0};std::vector<uint32_t> before(48*48*9),after(before.size());gpu.capture(state,before.data());env[1]=256;
    auto feedback=[&](int x,int y){std::vector<int> old=expected;draw(gpu,reference,{int(0x65000000),x|(y<<16),x|(y<<8),8|(1<<16)},env);for(int i=0;i<8;i++)expected[y*1024+x+i]=old[y*1024+x+i];};
    feedback(0,0);feedback(32,32);gpu.capture(state,after.data());for(int y=16*3;y<24*3;y++)for(int x=16*3;x<24*3;x++)assert(before[y*144+x]==after[y*144+x]);
    // Sampling a freshly drawn HD triangle must retain every subpixel, including
    // pixels that differ from an upscaled native-resolution image.
    draw(gpu,reference,{int(0x65000000),128|(128<<16),16|(16<<8),8|(8<<16)},env);
    int wideState[]={0,0,0,0,1440,0,144,0};std::vector<uint32_t> copied(144*144*9);gpu.capture(wideState,copied.data());for(int y=0;y<24;y++)for(int x=0;x<24;x++)assert(copied[(128*3+y)*432+128*3+x]==before[(16*3+y)*144+16*3+x]);
    // A real overlapping texture copy must read its pre-draw snapshot, not pixels
    // overwritten earlier in the same primitive.
    std::fill(expected.begin(),expected.end(),0);for(int x=0;x<16;x++)expected[x]=x+1;gpu.set(expected.data());auto old=expected;draw(gpu,reference,{int(0x65000000),2,0,8|(1<<16)},env);for(int x=0;x<8;x++)expected[x+2]=old[x];compare(gpu,expected,"feedback snapshot");
    env[1]=0;env[6]=1;draw(gpu,reference,{int(0x600000ff),16|(16<<16),16|(16<<16)},env);int word=0x03e003e0;gpu.upload(&word,1,0,16,16,2,2,2);compare(gpu,expected,"masked upload after deferred draw");
    // 4-bit CLUT entries, including STP and opaque texels, use the same ordered
    // raster pipeline as direct-color polygons and retain PS1 blend arithmetic.
    std::fill(expected.begin(),expected.end(),0);for(int y=0;y<8;y++)for(int x=0;x<2;x++)expected[(200+y)*1024+512+x]=0x3210;for(int i=0;i<16;i++)expected[300*1024+i]=((i+1)&31)|((i&1)?32768:0);gpu.set(expected.data());env[1]=8;env[6]=0;
    draw(gpu,reference,{int(0x600000ff),0,8|(8<<16)},env);draw(gpu,reference,{int(0x67000000),0,int(uint32_t(300<<6)<<16)|(200<<8),8|(8<<16)},env);compare(gpu,expected,"paletted semitransparency");
    std::fill(expected.begin(),expected.end(),0);gpu.set(expected.data());compare(gpu,expected,"restore after queued HD writes");
    gpu.capture(state,after.data());auto revision=gpu.revision();gpu.fill(0x00ff00,512|(256<<16),16|(1<<16));assert(gpu.revision()==revision);gpu.fill(0x00ff00,16|(16<<16),16|(1<<16));assert(gpu.revision()>revision);
    int wrappedState[]={0,1007,510,0,320,0,4,0};std::vector<uint32_t> wrapped(32*4*9);gpu.capture(wrappedState,wrapped.data());revision=gpu.revision();gpu.fill(0x0000ff,0,16|(1<<16));assert(gpu.revision()>revision);revision=gpu.revision();gpu.fill(0x0000ff,64|(64<<16),16|(1<<16));assert(gpu.revision()==revision);
    gpu.wait();std::puts("3x fast native Vulkan: ordered masks/blending, feedback snapshots, untouched HD gaps, masked uploads, restore and visible-frame reuse passed.");
}
}
// Downsampled pictures against the same averages taken here from the full-size capture.
void downsampling(Device& device,int scale){
    NativeVulkanGpu gpu(device.context,scale);int env[7]={0,0,0,0,1023|(511<<10),0,0};std::vector<int> words;std::mt19937 random(0x424f58);
    auto add=[&](std::vector<int> packet){words.push_back(int(packet.size()));words.insert(words.end(),packet.begin(),packet.end());words.insert(words.end(),env,env+7);};
    add({0x60305070,0,64|(48<<16)});for(int i=0;i<9;i++){auto at=[&]{return int(24+random()%40)|(int(random()%48)<<16);};add({int(0x20000000|(random()&0xffffff)),at(),at(),at()});}
    gpu.batch(words.data(),words.size());
    const int state[]={0,0,0,0,640,0,48,0},W=64*scale,H=48*scale;std::vector<uint32_t> full(W*H),out(W*H);gpu.capture(state,full.data());
    auto channel=[](uint32_t pixel,int c){return int(pixel>>(c*8))&255;};auto near=[](int actual,double expected){return std::abs(actual-expected)<=1.01;};
    assert(!Downsample::of(Downsample::BOX,scale,scale).mode&&!Downsample::of(Downsample::ADAPTIVE,scale+1,scale).mode);
    unsigned smoothed=0,kept=0;
    for(int target=1;target<scale;target++){
        const int w=64*target,h=48*target;gpu.capture(state,out.data(),Downsample::of(Downsample::BOX,target,scale));
        for(int y=0;y<h;y++)for(int x=0;x<w;x++)for(int c=0;c<3;c++){double sum=0;
            // One output pixel is scale by scale steps of a grid on which both pictures line up.
            for(int j=0;j<scale;j++)for(int i=0;i<scale;i++)sum+=channel(full[(y*scale+j)/target*W+(x*scale+i)/target],c);
            assert(near(channel(out[y*w+x],c),sum/(scale*scale)));}
        gpu.capture(state,out.data(),Downsample::of(Downsample::ADAPTIVE,target,scale));
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){
            const int cx=x/scale*scale,cy=y/scale*scale;bool flat=true;for(int j=0;j<scale;j++)for(int i=0;i<scale;i++)flat&=full[(cy+j)*W+cx+i]==full[cy*W+cx];
            if(flat){assert(out[y*W+x]==full[y*W+x]);kept++;continue;}
            const int reach=(scale+target-1)/target,step=reach>3?2:1;double sums[3]{},total=0;
            for(int j=1-reach;j<reach;j+=step)for(int i=1-reach;i<reach;i+=step){int weight=(reach-std::abs(i))*(reach-std::abs(j));uint32_t from=full[std::clamp(y+j,0,H-1)*W+std::clamp(x+i,0,W-1)];for(int c=0;c<3;c++)sums[c]+=channel(from,c)*weight;total+=weight;}
            bool average=true;for(int c=0;c<3;c++)average&=near(channel(out[y*W+x],c),sums[c]/total);
            assert(average||out[y*W+x]==full[y*W+x]);smoothed+=average&&out[y*W+x]!=full[y*W+x];
        }
    }
    assert(kept&&smoothed);gpu.wait();std::printf("Downsampling from %dx: every lower resolution, box and adaptive, passed (%u smoothed, %u kept).\n",scale,smoothed,kept);
}
// A surface in perspective made of PGXP corners: no cracks or overlaps, textures bent as the surface is,
// and the console's own picture untouched.
void precision(Device& device,int scale){
    auto context=device.context;context.orderedColor=false;NativeVulkanGpu gpu(context,scale);std::vector<int> vram(1024*512);Raster reference{vram.data(),nullptr};
    // Texture page 8 (512,0): each texel says where it is, 32 by 32, in direct colour.
    for(int v=0;v<32;v++)for(int u=0;u<32;u++)vram[v*1024+512+u]=0x8000|u|v<<5;gpu.set(vram.data());
    constexpr int CELLS=3;
    struct Point{double x,y,z;int xy,corner;};std::vector<Point> points;
    for(int j=0;j<=CELLS;j++)for(int i=0;i<=CELLS;i++){double s=double(i)/CELLS,t=double(j)/CELLS,z=300+1500*t+200*s,x=128+(s*400-200)*300/z,y=8+150*(1-300/z)*1.2;Point p{x,y,z,0,0};int ix=int(std::floor(x)),iy=int(std::floor(y));
        p.corner=int(std::lround((x-ix)*64))|int(std::lround((y-iy)*64))<<8|int(std::lround(z))<<16;p.xy=(ix&65535)|int(uint32_t(iy)<<16);p.x=ix+std::lround((x-ix)*64)/64.0;p.y=iy+std::lround((y-iy)*64)/64.0;p.z=std::lround(z);points.push_back(p);}
    const int W=256*scale,H=140*scale,state[]={0,0,0,0,2560,0,140,0};std::vector<uint32_t> pictures[3];
    for(int pass=0;pass<3;pass++){
        // 0: opaque texture (graphics path). 1: the same through the ordered compute path. 2: additive flat colour.
        int env[7]={0,(2<<7)|8|(pass==2?32:0),0,0,1023|(511<<10),0,pass==1?2:0};std::vector<int> words,corners;gpu.fill(0,0,512|(256<<16));for(int y=0;y<256;y++)std::fill_n(vram.begin()+y*1024,512,0);
        for(int j=0;j<CELLS;j++)for(int i=0;i<CELLS;i++){const int at=j*(CELLS+1)+i,index[4]={at,at+1,at+CELLS+1,at+CELLS+2},u0=i*31/CELLS,u1=(i+1)*31/CELLS,v0=j*31/CELLS,v1=(j+1)*31/CELLS;std::vector<int> packet;
            auto xy=[&](int k){return points[index[k]].xy;};
            if(pass==2)packet={int(0x2a101010),xy(0),xy(1),xy(2),xy(3)};else packet={int(0x2d808080),xy(0),u0|v0<<8,xy(1),u1|v0<<8|(env[1]<<16),xy(2),u0|v1<<8,xy(3),u1|v1<<8};
            words.push_back(int(packet.size()));words.insert(words.end(),packet.begin(),packet.end());words.insert(words.end(),env,env+7);for(int k:index)corners.push_back(points[k].corner);reference.e=env;reference.polygon(packet.data(),uint32_t(packet[0])>>24);}
        gpu.batch(words.data(),int(words.size()),corners.data(),int(corners.size()));pictures[pass].resize(W*H);gpu.capture(state,pictures[pass].data());compare(gpu,vram,"native picture under PGXP");
    }
    unsigned inside=0,bent=0,wrong=0,differ=0;
    for(int y=0;y<H;y++)for(int x=0;x<W;x++){
        const double px=double(x)/scale,py=double(y)/scale;bool covered=false,edge=false;double u=0,v=0,flatV=0;
        for(int j=0;j<CELLS&&!covered;j++)for(int i=0;i<CELLS&&!covered;i++){const int at=j*(CELLS+1)+i,corner[4]={at,at+1,at+CELLS+1,at+CELLS+2},us[4]={i*31/CELLS,(i+1)*31/CELLS,i*31/CELLS,(i+1)*31/CELLS},vs[4]={j*31/CELLS,j*31/CELLS,(j+1)*31/CELLS,(j+1)*31/CELLS};
            for(int half=0;half<2&&!covered;half++){const Point *a=&points[corner[half]],*b=&points[corner[half+1]],*c=&points[corner[half+2]];auto cross=[](double ax,double ay,double bx,double by){return ax*by-ay*bx;};
                double area=cross(b->x-a->x,b->y-a->y,c->x-a->x,c->y-a->y),wb=cross(px-a->x,py-a->y,c->x-a->x,c->y-a->y)/area,wc=cross(b->x-a->x,b->y-a->y,px-a->x,py-a->y)/area,wa=1-wb-wc,least=std::min({wa,wb,wc});edge|=std::abs(least)<1e-3;
                if(least>=1e-3){covered=true;double na=wa/a->z,nb=wb/b->z,nc=wc/c->z,n=na+nb+nc;u=(na*us[half]+nb*us[half+1]+nc*us[half+2])/n;v=(na*vs[half]+nb*vs[half+1]+nc*vs[half+2])/n;
                    // Reads stay inside the triangle's own texels, whose far edge is exclusive.
                    u=std::clamp(u+0.5,double(std::min({us[half],us[half+1],us[half+2]})),std::max({us[half],us[half+1],us[half+2]})-0.001);v=std::clamp(v+0.5,double(std::min({vs[half],vs[half+1],vs[half+2]})),std::max({vs[half],vs[half+1],vs[half+2]})-0.001);flatV=wa*vs[half]+wb*vs[half+1]+wc*vs[half+2];}}}
        const uint32_t textured=pictures[0][y*W+x],ordered=pictures[1][y*W+x],flat=pictures[2][y*W+x]&0xffffff;differ+=textured!=ordered;
        // Added exactly once everywhere on the surface: nothing missing between triangles, nothing doubled.
        assert(flat==0||flat==0x101010);if(covered)assert(flat==0x101010);else if(!edge)assert(flat==0);
        if(!covered||edge)continue;inside++;const int gotU=int(ordered>>19)&31,gotV=int(ordered>>11)&31;
        assert(std::abs(gotU+0.5-u)<=0.55&&std::abs(gotV+0.5-v)<=0.55);wrong+=gotU!=int(u)||gotV!=int(v);bent+=std::abs(flatV+0.5-v)>1;
    }
    assert(inside>5000&&bent>inside/20&&wrong<inside/50&&differ<inside/500);
    std::printf("PGXP %dx: %u pixels without cracks or overlaps, textures in perspective (%u would have bent by over a texel, %u edge texels differ from exact, %u between drawing paths), native picture unchanged.\n",scale,inside,bent,wrong,differ);
}
// Runahead: drawing between hold(false) and hold(true) must leave no trace, native or enhanced, field after field.
void runahead(Device& device,int scale,bool ordered){
    auto context=device.context;if(ordered&&!context.orderedColor)return;context.orderedColor=ordered;NativeVulkanGpu plain(context,scale),ahead(context,scale);
    uint32_t seed=12345;auto random=[&](int n){seed=seed*1664525u+1013904223u;return int((seed>>8)%uint32_t(n));};
    std::vector<int> vram(1024*512);for(int& p:vram)p=random(65536);plain.set(vram.data());ahead.set(vram.data());
    const int state[]={0x20000,0,0,0,2560,0,240,0};std::vector<uint32_t> a(320*240*scale*scale),b(a);std::vector<int> x(vram),y(vram);
    auto field=[&](std::initializer_list<NativeVulkanGpu*> targets){
        std::vector<int> words;
        for(int i=0;i<40;i++){int env[7]={0,(random(3)<<7)|random(16)|(random(4)<<5),0,0,1023|(511<<10),0,random(3)};auto xy=[&]{return random(400)|(random(300)<<16);};
            std::vector<int> p;if(i&1)p={int(0x2c808080)|(random(2)<<25),xy(),random(65536),xy(),random(65536)|(env[1]<<16),xy(),random(65536),xy(),random(65536)};else p={int(0x30000000)|random(1<<24),xy(),random(1<<24),xy(),random(1<<24),xy()};
            words.push_back(int(p.size()));words.insert(words.end(),p.begin(),p.end());words.insert(words.end(),env,env+7);}
        const int color=random(1<<24),at=random(300)|(random(200)<<16),from=random(500)|(random(200)<<16),to=(512+random(300))|(random(200)<<16),size=(1+random(100))|((1+random(100))<<16);std::vector<int> data(64);for(int& v:data)v=int(uint32_t(random(65536))<<16)|random(65536);
        for(auto* gpu:targets){gpu->batch(words.data(),int(words.size()));gpu->fill(color,at,size);gpu->copy(from,to,size,0);gpu->upload(data.data(),64,0,at&1023,(at>>16)&511,16,128,0);gpu->batch(words.data(),int(words.size()));}
    };
    for(int i=0;i<12;i++){
        field({&plain,&ahead});ahead.hold(false);for(int n=0;n<=i%3;n++)field({&ahead});if(i%4==1)ahead.read(y.data());ahead.capture(state,b.data());ahead.hold(true);
        if(i%3==2){plain.read(x.data());ahead.read(y.data());assert(x==y);}
        plain.capture(state,a.data());ahead.capture(state,b.data());assert(a==b);
    }
    plain.wait();ahead.wait();std::printf("Runahead %dx%s: 12 fields put back exactly.\n",scale,ordered?" ordered":"");
}
// Texture filtering: the console's own picture is untouched, flat pictures stay exact, both drawing paths agree, and
// bilinear is the four nearest texels weighted by distance.
void filtering(Device& device,int scale){
    auto context=device.context;context.orderedColor=false;NativeVulkanGpu gpu(context,scale);std::vector<int> vram(1024*512);Raster reference{vram.data(),nullptr};
    // 8-bit texture at (512,0), 32 by 32 texels, with entry 0 transparent; palette at (0,480).
    auto index=[](int u,int v){return (u*7+v*13+(u*v)/3)%9;};auto entry=[](int i){return i?(i*3)|((31-i*2)<<5)|((i*5%32)<<10):0;};
    for(int v=0;v<32;v++)for(int u=0;u<32;u+=2)vram[v*1024+512+u/2]=index(u,v)|index(u+1,v)<<8;for(int i=0;i<256;i++)vram[480*1024+i]=entry(i);gpu.set(vram.data());
    const int W=128*scale,H=128*scale,state[]={0,0,0,0,1280,0,128,0};std::vector<uint32_t> pictures[2][3],flat[3];
    for(int path=0;path<2;path++)for(int mode=0;mode<3;mode++){
        // Path 1 checks the mask bit, which sends it through the ordered compute shader.
        int env[7]={0,(1<<7)|8,0,0,1023|(511<<10),0,path?2:0};auto quad=[&](int size,int texels){int clut=(480<<6)<<16,at=8|8<<16;
            std::vector<int> p={int(0x2d808080),at,clut,at+size,texels|(env[1]<<16),at+(size<<16),texels<<8,at+size+(size<<16),texels|texels<<8},words={int(p.size())};words.insert(words.end(),p.begin(),p.end());words.insert(words.end(),env,env+7);
            gpu.fill(0,0,512|(256<<16));for(int y=0;y<256;y++)std::fill_n(vram.begin()+y*1024,512,0);reference.e=env;reference.polygon(p.data(),0x2d);gpu.batch(words.data(),int(words.size()));};
        psxTextureFilter=mode;quad(96,31);pictures[path][mode].resize(W*H);gpu.capture(state,pictures[path][mode].data());compare(gpu,vram,"native picture under texture filtering");
        if(!path){quad(31,31);flat[mode].resize(W*H);gpu.capture(state,flat[mode].data());}
    }
    psxTextureFilter=0;assert(flat[0]==flat[1]&&flat[0]==flat[2]);unsigned changed=0,checked=0,differ=0;
    for(int mode=0;mode<3;mode++)for(int i=0;i<W*H;i++){bool same=true;for(int k=0;k<24;k+=8)same&=std::abs((int(pictures[0][mode][i]>>k)&255)-(int(pictures[1][mode][i]>>k)&255))<=9;differ+=!same;} // 9: one step of the 5-bit colour.
    for(int y=0;y<96*scale;y++)for(int x=0;x<96*scale;x++){
        const uint32_t near=pictures[1][0][(y+8*scale)*W+x+8*scale]&0xffffff,got=pictures[1][1][(y+8*scale)*W+x+8*scale]&0xffffff;const double s=double(x)*31/(96*scale)+0.5,t=double(y)*31/(96*scale)+0.5; // The console rounds coordinates to the nearest texel.
        changed+=near!=got;assert(!near==!got);assert(!near==!(pictures[1][2][(y+8*scale)*W+x+8*scale]&0xffffff));
        // Away from texel borders, the diagonal between the two triangles and the edges, where rounding may pick another texel.
        const double fs=s-std::floor(s),ft=t-std::floor(t);if(!near||fs<0.05||fs>0.95||ft<0.05||ft>0.95||std::abs(x+y-96*scale)<4*scale||s<1||t<1||s>29||t>29)continue;
        const int u0=int(std::floor(s-0.5)),v0=int(std::floor(t-0.5));double sum[3]{},total=0;
        for(int j=0;j<2;j++)for(int i=0;i<2;i++){int c=entry(index(u0+i,v0+j));double w=(i?s-0.5-u0:u0+1.5-s)*(j?t-0.5-v0:v0+1.5-t);if(!c)continue;for(int k=0;k<3;k++)sum[k]+=((c>>(k*5))&31)*w;total+=w;}
        for(int k=0;k<3;k++)assert(std::abs((int(got>>(16-k*8))&255)/8-sum[k]/total)<=1.35);checked++;
    }
    assert(changed>unsigned(96*96*scale*scale)/3&&checked>1000&&differ<unsigned(3*W*H)/200);std::printf("Texture filtering %dx: %u pixels smoothed, %u match bilinear, flat pictures and the native picture unchanged (%u of three pictures' pixels differ between drawing paths).\n",scale,changed,checked,differ);
}
int main(){std::setvbuf(stdout,nullptr,_IONBF,0);try{footprints();{Device device;raster(device,1);raster(device,2);raster(device,3);for(int scale=2;scale<=5;scale++){downsampling(device,scale);precision(device,scale);filtering(device,scale);}for(int scale:{1,2,4}){runahead(device,scale,false);runahead(device,scale,true);}fastRaster(device);}if(validationErrors)throw std::runtime_error(std::to_string(validationErrors)+" Vulkan validation errors");return 0;}catch(const std::exception& error){std::fprintf(stderr,"FAIL: %s\n",error.what());return 1;}}
