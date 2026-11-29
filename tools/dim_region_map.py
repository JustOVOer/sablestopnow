from PIL import Image
im=Image.open(r'G:\javadev\sablestop\智能尺寸参考图\直线尺寸判定范围.png').convert('RGB')
# classify: blue (30,150,220), green (140,200,50), yellow (240,220,0), black, white
colors={'B':(0,150,220),'G':(140,200,50),'Y':(240,220,0),'K':(0,0,0),'W':(255,255,255)}
for y in range(0,448,22):
    row=''
    for x in range(0,600,15):
        r,g,b=im.getpixel((x,y))
        best=min(colors,key=lambda k: (r-colors[k][0])**2+(g-colors[k][1])**2+(b-colors[k][2])**2)
        row+=best
    print(f'{y:3d} {row}')
