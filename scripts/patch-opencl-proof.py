#!/usr/bin/env python3
"""Instrument the pinned upstream without altering kernel math or synchronization.
Counters reflect only successful CL_DEVICE_TYPE_GPU commands / scheduler dispatches.
No prompt/tensor contents logged. Exact-match substitutions fail closed.
"""
from pathlib import Path
import sys
root=Path(sys.argv[1])
def change(path, edits):
    text=path.read_text()
    for before, after in edits:
        if text.count(before)!=1: raise RuntimeError(f"Expected unique source marker: {before[:80]}")
        text=text.replace(before,after,1)
    path.write_text(text)
change(root/"ggml/src/ggml-opencl/ggml-opencl.cpp",[
    ("#include <cstdint>","#include <cstdint>\n#include <atomic>\nstatic std::atomic<uint64_t> nf_gpu_enqueues{0},nf_gpu_syncs{0};\nextern \"C\" __attribute__((visibility(\"default\"))) uint64_t nf_opencl_gpu_enqueues(){return nf_gpu_enqueues.load();}\nextern \"C\" __attribute__((visibility(\"default\"))) uint64_t nf_opencl_gpu_syncs(){return nf_gpu_syncs.load();}"),
    ("struct ggml_backend_opencl_context {\n    int ref_count;","struct ggml_backend_opencl_context {\n    bool nf_gpu_device = false;\n    int ref_count;"),
    ("backend_ctx->device     = dev_ctx->device;","backend_ctx->device     = dev_ctx->device;\n    backend_ctx->nf_gpu_device = (dev_ctx->device_type & CL_DEVICE_TYPE_GPU) != 0;"),
    ("CL_CHECK(clEnqueueNDRangeKernel(queue, kernel, work_dim, NULL, global_work_size, local_work_size, 0, NULL, &evt));","CL_CHECK(clEnqueueNDRangeKernel(queue, kernel, work_dim, NULL, global_work_size, local_work_size, 0, NULL, &evt));\n        if(nf_gpu_device) nf_gpu_enqueues.fetch_add(1,std::memory_order_relaxed);"),
    ("CL_CHECK(clEnqueueNDRangeKernel(queue, kernel, work_dim, NULL, global_work_size, local_work_size, 0, NULL, NULL));","CL_CHECK(clEnqueueNDRangeKernel(queue, kernel, work_dim, NULL, global_work_size, local_work_size, 0, NULL, NULL));\n        if(nf_gpu_device) nf_gpu_enqueues.fetch_add(1,std::memory_order_relaxed);"),
    ("CL_CHECK(clWaitForEvents(1, &evt));\n    CL_CHECK(clReleaseEvent(evt));\n}\n\n// Synchronizes the 'backend_ctx's device","CL_CHECK(clWaitForEvents(1, &evt));\n    CL_CHECK(clReleaseEvent(evt));\n    if(backend_ctx->nf_gpu_device) nf_gpu_syncs.fetch_add(1,std::memory_order_relaxed);\n}\n\n// Synchronizes the 'backend_ctx's device")
])
change(root/"ggml/src/ggml-backend.cpp",[
    ("#include <vector>","#include <vector>\n#include <atomic>\nstatic std::atomic<uint64_t> nf_opencl_splits{0};\nextern \"C\" __attribute__((visibility(\"default\"))) uint64_t nf_sched_opencl_splits(){return nf_opencl_splits.load();}"),
    ("enum ggml_status ec = ggml_backend_graph_compute_async(split_backend, &split->graph);\n            if (ec != GGML_STATUS_SUCCESS) {\n                return ec;\n            }","enum ggml_status ec = ggml_backend_graph_compute_async(split_backend, &split->graph);\n            if (ec != GGML_STATUS_SUCCESS) {\n                return ec;\n            }\n            if(strcmp(ggml_backend_name(split_backend),\"OpenCL\")==0) nf_opencl_splits.fetch_add(1,std::memory_order_relaxed);")
])
