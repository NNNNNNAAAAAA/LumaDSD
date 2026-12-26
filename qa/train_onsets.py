"""Rebuild the tiny onset detector. Only synthetic signals, no recordings or lyrics.
Run with NumPy and CPU PyTorch. The two outputs estimate syllable attacks and voicing.
"""
from pathlib import Path
import base64
import numpy as np
import torch
from torch import nn

rng = np.random.default_rng(1287)
torch.manual_seed(1287)
torch.set_num_threads(3)
u = rng.uniform
edges = np.array([3,5,7,9,11,13,15,17,19,21,24,27,30,34,38,43,48,54,61,69,78,88,99,112,128])
sr = 8000


def example():
    seconds = 5
    n = sr * seconds
    x = np.arange(n) / sr
    voice = np.zeros(n)
    backing = np.zeros(n)
    frames = np.arange(128, n - 127, 160) / sr
    onset = np.zeros_like(frames)
    active = np.zeros_like(frames)
    pitch = u(115, 355)
    t = u(.14, .55)
    while t < seconds-.18:
        step = u(.15, .55) if u()<.8 else u(.48,1.32)
        length = step*u(.55,1) if u()<.45 else step*u(.88,1.05)
        sl = slice(round(t*sr),round((t+length)*sr))
        a = x[sl]-t
        f = pitch*2**(rng.integers(-5,6)/12)
        phase = np.cumsum(f*(1+u(-.09,.09)*a+u(0,.026)*np.sin(2*np.pi*a*u(4,7))))*2*np.pi/sr
        y = np.zeros_like(a)
        formants = [(u(280,900),u(70,170)),(u(950,2250),u(110,210)),(u(2400,3300),u(150,310))]
        for h in range(1,min(19,int(3800/f)+1)):
            amp = .12+sum(np.exp(-.5*((h*f-c)/width)**2) for c,width in formants)
            y += amp*np.sin(h*phase+u(0,6.28))/h**.55
        # Include breathy and open vowels with different harmonic rolloff.
        if u()<.42:
            h = np.arange(1,min(11,int(3800/f)+1))[:,None]
            y = (.45*y + .8*(np.sin(h*phase+u(0,6.28,(len(h),1)))*rng.random((len(h),1))/h**.6).sum(0))
        attack = u(.008,.08)
        y *= np.clip(np.minimum(a/attack,(length-a)/u(.02,.11)),0,1)
        if u()<.68:
            y += rng.normal(0,u(.01,.15),len(a))*np.exp(-a/u(.008,.04))
        voice[sl] += y*u(.4,1.6)
        onset = np.maximum(onset,np.exp(-.5*((frames-t-.02)/.025)**2))
        active[(frames>=t)&(frames<t+length)] = 1
        t += step
    if u()<.13:
        voice *= 0
        onset *= 0
        active *= 0
    echo = int(u(200,1500))
    voice[echo:] += voice[:-echo]*u(0,.35)
    # Sustained accompaniment shouldn't count as a new syllable or keep
    # a line open during an instrumental break.
    if u()<.79:
        for _ in range(rng.integers(1,6)):
            f = 110*2**(rng.integers(-9,33)/12)
            phase = 2*np.pi*f*x+u(0,6.28)
            envelope = u(.04,.28)*(.78+.22*np.sin(u(.5,8)*x))
            backing += envelope*(np.sin(phase)+u(.05,.4)*np.sin(2*phase))
    beat = u(.18,.63)
    # Vary attack strength, beat position and instrumentation independently.
    drum_only = u()<.26
    decay = u(.015,.095)
    drum = u(.06,.68)
    for t in np.arange(u(0,beat),seconds,beat):
        sl = slice(round(t*sr),round((t+beat*2)*sr))
        a = x[sl]-t
        backing[sl] += np.exp(-a/decay)*(np.sin(2*np.pi*a*u(55,195))+rng.normal(0,drum,a.size))
        if drum_only:
            continue
        for _ in range(rng.integers(0,5)):
            f = 110*2**(rng.integers(-7,28)/12)
            backing[sl] += .35*np.exp(-a/u(.12,.95))*(np.sin(a*2*np.pi*f)+.34*np.sin(a*4*np.pi*f))
    y = (voice + backing*u(.025,1.35)+rng.normal(0,u(0,.035),n))*u(.01,.28)
    return y,np.stack([onset,active],-1)


def dataset(count):
    signals, labels = zip(*(example() for _ in range(count)))
    audio = torch.tensor(np.stack(signals),dtype=torch.float32)
    window = audio.unfold(1,256,160)*torch.hann_window(256,periodic=False)
    energy = torch.fft.rfft(window).abs().square()
    bands = torch.stack([energy[:,:,a:b].mean(-1) for a,b in zip(edges,edges[1:])],-1)
    z = torch.log(bands+1e-8)
    z = z.unfold(1,11,1).transpose(-1,-2)
    delta = (z-z.mean(-2,keepdim=True))*.35
    tone = (z[:,:,5]-z[:,:,5].mean(-1,keepdim=True))*.2
    data = torch.cat([delta.flatten(2),tone],-1).clamp(-4,4)
    return data.reshape(-1,288),torch.tensor(np.stack(labels)[:,5:-5],dtype=torch.float32).reshape(-1,2)


model = nn.Sequential(nn.Linear(288,32),nn.ReLU(),nn.Linear(32,16),nn.ReLU(),nn.Linear(16,2))
opt = torch.optim.AdamW(model.parameters(),lr=.003)
loss = nn.BCEWithLogitsLoss(pos_weight=torch.tensor([3.,1.]))
test, truth = dataset(60)
for epoch in range(72):
    if epoch==52: opt.param_groups[0]["lr"]=.001
    inputs,y = dataset(128)
    for _ in range(2):
        for batch in torch.randperm(len(inputs)).split(384):
            opt.zero_grad()
            loss(model(inputs[batch]),y[batch]).backward()
            opt.step()
    if epoch%4==3:
        print(epoch,float(loss(model(test),truth).detach()),flush=True)
# Per-output scaling keeps the offline Java model compact.
blob = bytearray()
with torch.no_grad():
    for layer in (model[0],model[2],model[4]):
        w = layer.weight.numpy()
        scale = np.max(np.abs(w),axis=1)/127
        blob.extend(np.stack([scale,layer.bias.numpy()],-1).astype('<f4').tobytes())
        blob.extend(np.round(w/scale[:,None]).astype('int8').tobytes())
        layer.weight.copy_(torch.from_numpy(np.round(w/scale[:,None])*scale[:,None]))
    pred = torch.sigmoid(model(test))
    hit = (pred[:,0]>.55)&(truth[:,0]>.45)
    print("Synthetic frame precision and recall",hit.sum()/(pred[:,0]>.55).sum(),hit.sum()/(truth[:,0]>.45).sum())
data = base64.b64encode(blob).decode()
out = Path(__file__).resolve().parents[1] / 'src' / 'VoiceWeights.java'
out.write_bytes(('package net.lumadsd.tv;\n\n// Generated by qa/train_onsets.py using synthetic audio.\n'
                 'final class VoiceWeights {\n    static final String DATA=\n'+
                 '+\n'.join('        "'+data[i:i+100]+'"' for i in range(0,len(data),100))+';\n}\n').encode())