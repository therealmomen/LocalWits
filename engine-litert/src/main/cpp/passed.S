// Jumps to the function of the driver with all arguments as they are.
.macro pass name
    .globl \name
    .type \name, %function
    .p2align 2
\name:
    bti c
    adrp x16, to_\name
    ldr x16, [x16, :lo12:to_\name]
    br x16
    .size \name, . - \name
.endm

.arch armv8.5-a
.text
pass clBuildProgram
pass clCompileProgram
pass clCreateBuffer
pass clCreateBufferWithProperties
pass clCreateContext
pass clCreateContextFromType
pass clCreateImage
pass clCreateImageWithProperties
pass clCreateKernelsInProgram
pass clCreatePipe
pass clCreateProgramWithBuiltInKernels
pass clCreateProgramWithIL
pass clCreateSampler
pass clCreateSamplerWithProperties
pass clCreateSubBuffer
pass clCreateSubDevices
pass clCreateUserEvent
pass clCreateImage2D
pass clCreateImage3D
pass clCloneKernel
pass clEnqueueBarrier
pass clEnqueueBarrierWithWaitList
pass clEnqueueCopyBuffer
pass clEnqueueCopyBufferRect
pass clEnqueueCopyBufferToImage
pass clEnqueueCopyImage
pass clEnqueueCopyImageToBuffer
pass clEnqueueFillBuffer
pass clEnqueueFillImage
pass clEnqueueMapBuffer
pass clEnqueueMapImage
pass clEnqueueMarker
pass clEnqueueMarkerWithWaitList
pass clEnqueueMigrateMemObjects
pass clEnqueueNativeKernel
pass clEnqueueReadBuffer
pass clEnqueueReadBufferRect
pass clEnqueueReadImage
pass clEnqueueSVMFree
pass clEnqueueSVMMap
pass clEnqueueSVMMemcpy
pass clEnqueueSVMMemFill
pass clEnqueueSVMMigrateMem
pass clEnqueueSVMUnmap
pass clEnqueueTask
pass clEnqueueUnmapMemObject
pass clEnqueueWaitForEvents
pass clEnqueueWriteBuffer
pass clEnqueueWriteBufferRect
pass clEnqueueWriteImage
pass clFinish
pass clFlush
pass clGetCommandQueueInfo
pass clGetContextInfo
pass clGetDeviceAndHostTimer
pass clGetDeviceIDs
pass clGetDeviceInfo
pass clGetEventInfo
pass clGetEventProfilingInfo
pass clGetHostTimer
pass clGetImageInfo
pass clGetKernelArgInfo
pass clGetKernelInfo
pass clGetKernelSubGroupInfo
pass clGetKernelWorkGroupInfo
pass clGetMemObjectInfo
pass clGetPipeInfo
pass clGetPlatformIDs
pass clGetPlatformInfo
pass clGetProgramBuildInfo
pass clGetProgramInfo
pass clGetSamplerInfo
pass clGetSupportedImageFormats
pass clLinkProgram
pass clReleaseCommandQueue
pass clReleaseContext
pass clReleaseDevice
pass clReleaseEvent
pass clReleaseKernel
pass clReleaseMemObject
pass clReleaseProgram
pass clReleaseSampler
pass clRetainCommandQueue
pass clRetainContext
pass clRetainDevice
pass clRetainEvent
pass clRetainKernel
pass clRetainMemObject
pass clRetainProgram
pass clRetainSampler
pass clSetCommandQueueProperty
pass clSetContextDestructorCallback
pass clSetDefaultDeviceCommandQueue
pass clSetEventCallback
pass clSetKernelArg
pass clSetKernelArgSVMPointer
pass clSetKernelExecInfo
pass clSetMemObjectDestructorCallback
pass clSetProgramReleaseCallback
pass clSetProgramSpecializationConstant
pass clSetUserEventStatus
pass clSVMAlloc
pass clSVMFree
pass clUnloadCompiler
pass clUnloadPlatformCompiler
pass clWaitForEvents

.section .note.GNU-stack, "", %progbits
