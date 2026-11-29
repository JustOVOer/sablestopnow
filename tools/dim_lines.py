from PIL import Image
im=Image.open(r'G:\javadev\sablestop\智能尺寸参考图\直线尺寸判定范围.png').convert('RGB')
# for selected rows, print black x runs
for y in [0,50,100,150,200,225,250,300,350,400,447]:
    runs=[]; start=None
    for x in range(0,600):
        r,g,b=im.getpixel((x,y)); black=(r<40 and g<40 and b<40)
        if black and start is None: start=x
        if not black and start is not None:
            runs.append((start,x-1)); start=None
    if start is not None: runs.append((start,599))
    print(y,runs)
