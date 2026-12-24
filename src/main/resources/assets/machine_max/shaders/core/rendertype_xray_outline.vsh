#version 150

// Machine-Max: 武器快切 3D 载体 X-ray 外轮廓勾边着色器 - 顶点着色器

in vec3 Position;
in vec2 UV0;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 texCoord0;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    texCoord0 = UV0;
}
