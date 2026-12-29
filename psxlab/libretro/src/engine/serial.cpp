// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "serial.h"
#include "bus.h"

namespace psxlab {

Reply SerialPad::exchange(int value){
    value&=255;
    if(type==3)return {255,false};
    if(finished)return {255,false};
    if(!selected){
        if(value!=1){finished=true;return {255,false};}
        int toggle=state->toggles;if(((toggle-lastToggle)&1)!=0&&!locked&&!state->forceAnalog&&type==0)analog=!analog;lastToggle=toggle;state->analogMode=analog;
        selected=true;return {255,true};
    }
    if(!haveResponse){
        command=value;
        if(type==4){
            if(command!=0x42){finished=true;return {255,false};}
            // ID 12h, 5Ah, two button bytes (0 = pressed), then the signed movement since the last poll.
            auto take=[](int& left){int n=std::max(-128,std::min(127,left));left-=n;return n&255;};
            int dx=take(state->mouseX),dy=take(state->mouseY);
            response={0x12,0x5a,0xff,0xfc&~((state->mouseButtons&2?4:0)|(state->mouseButtons&1?8:0)),dx,dy};
            haveResponse=true;index=1;return {response[0],true};
        }
        const PadState& snapshot=*state;
        if(type==5||type==6){
            if(command!=0x42){finished=true;return {255,false};}
            int held=snapshot.pressed;
            if(type==5){
                // neGcon: twist, then the analog I, II and L buttons. Start, the D-pad and R (R1) keep their places,
                // Triangle is B and Circle is A. Cross or R2 is I, Square or L2 is II; the D-pad twists fully.
                int twist=snapshot.leftX;if(twist>96&&twist<160){if(held&128)twist=0;else if(held&32)twist=255;}
                auto analog=[&](int button,int trigger,int pull){return (held&button)?255:pull>0?pull:(held&trigger)?255:0;};
                int buttons=~(held&0x38f8)&65535;
                response={0x23,0x5a,buttons&255,buttons>>8,twist,analog(0x4000,0x200,snapshot.rightTrigger),
                          analog(0x8000,0x100,snapshot.leftTrigger),(held&0x400)?255:0};
            }else{
                int buttons=~((snapshot.gunButtons&1?0x2000:0)|(snapshot.gunButtons&2?8:0)|(snapshot.gunButtons&4?0x4000:0))&65535;
                response={0x63,0x5a,buttons&255,buttons>>8,snapshot.gunX&255,snapshot.gunX>>8,snapshot.gunY&255,snapshot.gunY>>8};
            }
            haveResponse=true;index=1;return {response[0],true};
        }
        if(type!=0&&command!=0x42){finished=true;return {255,false};}
        if(command!=0x42&&command!=0x43&&!config){finished=true;return {255,false};}
        int id=config?0xf3:type==2?0x53:analog?0x73:0x41;
        if(command==0x42||(command==0x43&&!config)){
            int buttons=snapshot.buttonWord(analog||config);
            if(config||analog)response={id,0x5a,buttons&255,buttons>>8,snapshot.rightX,snapshot.rightY,snapshot.leftX,snapshot.leftY};
            else response={id,0x5a,buttons&255,buttons>>8};
        }else{
            response={0xf3,0x5a,0,0,0,0,0,0};
            switch(command){
                case 0x43:case 0x44:case 0x46:case 0x4c:case 0x48:break;
                case 0x45:response[2]=1;response[3]=2;response[4]=analog?1:0;response[5]=2;response[6]=1;break;
                case 0x47:response[4]=2;response[6]=1;break;
                case 0x4d:std::copy(rumbleMap.begin(),rumbleMap.end(),response.begin()+2);break;
                default:finished=true;return {255,false};
            }
        }
        haveResponse=true;index=1;return {response[0],true};
    }
    // index 1 is the dummy byte/5Ah sync; index 2..7 are command parameters.
    if(index>=2){
        int parameter=index-2;
        if(command==0x43&&parameter==0)config=value==1;
        if(command==0x44){if(parameter==0&&value<=1&&!state->forceAnalog){analog=value==1;state->analogMode=analog;}if(parameter==1)locked=(value&3)==3;}
        if(command==0x46&&parameter==0){int tail[4]={0,0,0,0};if(value==0){tail[0]=1;tail[1]=2;tail[2]=0;tail[3]=10;}else if(value==1){tail[0]=1;tail[1]=1;tail[2]=1;tail[3]=20;}for(int i=0;i<4;i++)response[4+i]=tail[i];}
        if(command==0x4c&&parameter==0)response[5]=value==0?4:value==1?7:0;
        if(command==0x48&&parameter==0)response[6]=value<=1?1:0;
        if(command==0x4d)rumbleMap[parameter]=value;
        if(command==0x42&&type<4){if(rumbleMap[parameter]==0)smallMotor=value&1;if(rumbleMap[parameter]==1)largeMotor=value;state->smallMotor=smallMotor;state->largeMotor=largeMotor;}
    }
    int result=response[index++];bool ack=index<int(response.size());if(!ack)finished=true;
    return {result,ack};
}

Reply SerialMultitap::exchange(int value){
    if(finished)return {255,false};
    if(position==0){
        if(value!=1){finished=true;return {255,false};}
        packet.fill(255);packet[1]=0x80;packet[2]=0x5a;
        for(int i=0;i<4;i++){
            auto* p=states[i];if(!p||p->controllerType==3)continue;
            bool analog=p->controllerType==2||(p->controllerType==0&&(p->startAnalog||p->forceAnalog));
            p->analogMode=analog;
            int at=3+i*8,buttons=p->buttonWord(analog);
            packet[at]=p->controllerType==2?0x53:analog?0x73:0x41;
            packet[at+1]=0x5a;packet[at+2]=buttons&255;packet[at+3]=buttons>>8;
            if(analog){packet[at+4]=p->rightX;packet[at+5]=p->rightY;packet[at+6]=p->leftX;packet[at+7]=p->leftY;}
        }
    }else if(position==1&&value!=0x42){finished=true;return {255,false};}
    if(position>=35){finished=true;return {255,false};}
    int result=packet[position++];finished=position==35;
    return {result,!finished};
}

std::vector<uint8_t> MemoryCard::formatted(){
    std::vector<uint8_t> image(Size,255);
    for(int sector=0;sector<36;sector++){
        int at=sector*128;std::fill(image.begin()+at,image.begin()+at+128,0);
        if(sector==0){image[at]='M';image[at+1]='C';}
        else if(sector<16){image[at]=0xa0;image[at+8]=image[at+9]=255;}
        else std::fill(image.begin()+at,image.begin()+at+4,255);
        int x=0;for(int i=0;i<127;i++)x^=image[at+i];image[at+127]=uint8_t(x);
    }
    std::copy(image.begin(),image.begin()+128,image.begin()+63*128);
    return image;
}

Reply MemoryCard::exchange(int value){
    value&=255;if(finished)return {255,false};
    int out=255;bool last=false;int at=step++;
    if(at==0){if(value!=0x81){finished=true;return {255,false};}return {255,true};}
    if(at==1){command=value;if(command!=0x52&&command!=0x57&&command!=0x53)last=true;out=flags;}
    else if(at==2)out=0x5a;
    else if(at==3)out=0x5d;
    else if(command==0x53){static const int id[]={0x5c,0x5d,4,0,0,0x80};out=id[at-4];last=at==9;}
    else if(at==4){address=value<<8;checksum=value;out=0;}
    else if(at==5){address|=value;checksum^=value;out=previous;}
    else if(command==0x52){
        if(at==6)out=0x5c;else if(at==7)out=0x5d;
        else if(at==8)out=address<1024?address>>8:255;
        else if(at==9){out=address<1024?address&255:255;last=address>=1024;}
        else if(at<138){out=data[size_t(address)*128+at-10];checksum^=out;}
        else if(at==138)out=checksum;
        else{out=0x47;last=true;}
    }else if(command==0x57){
        if(at<134){incoming[at-6]=uint8_t(value);checksum^=value;out=previous;}
        else if(at==134){result=address>=1024?255:checksum!=value?0x4e:0x47;out=previous;}
        else if(at==135)out=0x5c;
        else if(at==136)out=0x5d;
        else{out=result;last=true;if(result==0x47){
            // Only a write that alters the card is a change to persist; the new-card flag clears on any accepted write.
            size_t base=size_t(address)*128;
            if(memcmp(&data[base],incoming.data(),128)!=0){memcpy(&data[base],incoming.data(),128);dirty=true;}
            flags&=~8;
        }}
    }
    previous=value;if(last)finished=true;return {out,!last};
}

Sio0::Sio0(Bus& b,PadState* first,PadState* second):bus(b),padStates{first,second?second:&absent},pad(first),secondPad(padStates[1]){absent.controllerType=3;if(!second)secondPad=SerialPad(&absent);}

int Sio0::read(int offset,int width){
    if(width==4&&offset>=8)return read(offset,2)|(read(offset+2,2)<<16);
    if(offset<4){
        if(offset!=0)return peek(offset);
        if(width==1)return pop();
        if(width==2){int value=peek(0)|(peek(1)<<8);pop();return value;}
        int value=0;for(int i=0;i<4;i++)value|=pop()<<(i*8);return value;
    }
    int value=offset<8?status():offset<10?mode:offset<12?control:offset<14?0:baud;
    int shift=offset<8?(offset-4)*8:(offset&1)*8;
    return int((uint32_t(value)>>shift)&(width==1?255u:width==2?65535u:~0u));
}

void Sio0::write(int offset,int width,int value){
    if(width==4&&offset>=8){write(offset,2,value&65535);write(offset+2,2,int(uint32_t(value)>>16));return;}
    if(offset<4){if(offset==0){holding=value&255;holdingEnabled=(control&1)!=0;start();}return;}
    if(offset<8)return;
    int aligned=offset&~1,mask=width==1?255<<((offset&1)*8):65535;
    int old=aligned==8?mode:aligned==10?control:aligned==14?baud:0;
    int merged=(old&~mask)|((value<<((width==1?(offset&1):0)*8))&mask);
    if(aligned==8)mode=merged&0x13f;
    else if(aligned==14)baud=merged&65535;
    else if(aligned==10){
        if(merged&64){mode=control=baud=0;holding=transmitting=-1;transferTicks=ackDelay=ackWidth=0;irq=dsr=holdingEnabled=false;head=count=0;lastReceived=255;deselect();return;}
        if(merged&16)irq=false;
        if((control^merged)&0x2002){deselect();ackDelay=ackWidth=0;dsr=false;}
        control=merged&0x3f07;start();checkInterrupt();
    }
}

void Sio0::start(){
    if(transmitting>=0||holding<0||((control&1)==0&&!holdingEnabled))return;
    transmitting=holding;holding=-1;holdingEnabled=false;
    int factor=(mode&3)==2?16:(mode&3)==3?64:1;
    int bitTicks=std::max((baud*factor)&~1,1),bits=5+((mode>>2)&3);
    transferTicks=bitTicks*bits;
}

void Sio0::completeByte(){
    int incomingByte=255;bool ack=false;
    if(control&2){
        int slot=(control>>13)&1;if(selectedDevice==0)selectedDevice=transmitting==0x81?2:transmitting==1?1:3;
        Reply reply=selectedDevice==2&&cards[slot]?cards[slot]->exchange(transmitting):selectedDevice==1?((tapMask&(1u<<slot))?taps[slot].exchange(transmitting):(slot==0?pad:secondPad).exchange(transmitting)):Reply{255,false};
        incomingByte=reply.value;ack=reply.acknowledge;
    }
    if(control&6){receive(incomingByte);control&=~4;}
    transmitting=-1;bytesTransferred++;
    if(ack)ackDelay=AckDelay;
    checkInterrupt();start();
}

void Sio0::checkInterrupt(){
    int threshold=1<<((control>>8)&3);
    bool condition=((control&0x1000)&&dsr)||((control&0x800)&&count>=threshold)||((control&0x400)&&(status()&5));
    if(condition&&!irq){irq=true;bus.raiseInterrupt(7);}
}

void Sio0::tick(int cycles){
    start();checkInterrupt();
    while(cycles>0){
        int next=INT32_MAX;if(transferTicks>0)next=std::min(next,transferTicks);if(ackDelay>0)next=std::min(next,ackDelay);if(ackWidth>0)next=std::min(next,ackWidth);if(next==INT32_MAX)break;
        int amount=std::min(cycles,next);cycles-=amount;
        bool tx=transferTicks>0,delay=ackDelay>0,pulse=ackWidth>0;
        if(tx)transferTicks-=amount;if(delay)ackDelay-=amount;if(pulse)ackWidth-=amount;
        if(pulse&&ackWidth==0)dsr=false;
        if(delay&&ackDelay==0){dsr=true;ackWidth=AckWidth;ackPulses++;checkInterrupt();}
        if(tx&&transferTicks==0)completeByte();
    }
}
}  // namespace psxlab
