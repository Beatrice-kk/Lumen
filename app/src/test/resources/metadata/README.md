# Synthetic media fixture

`synthetic-location.mp4` contains two generated blue frames, no audio, and a location tag for a public landmark in Sydney. MediaDetailsTest uses it as a standalone video and as the embedded clip in a generated Motion Photo JPEG.

```sh
ffmpeg -f lavfi -i color=c=blue:s=32x24:r=5:d=0.4 -an -c:v libx264 -pix_fmt yuv420p -metadata 'location=-33.8568+151.2153/' -movflags +faststart synthetic-location.mp4
```
