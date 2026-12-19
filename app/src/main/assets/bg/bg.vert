#version 300 es
precision highp float;
in vec4 a_position;
in vec2 a_texCoord0;

out highp vec2 v_texCoord0;

void main()	{
    v_texCoord0.y = a_texCoord0.y * 0.9 + 0.025;
    v_texCoord0.x = a_texCoord0.x * 0.8 + 0.05;
    gl_Position = a_position;
}